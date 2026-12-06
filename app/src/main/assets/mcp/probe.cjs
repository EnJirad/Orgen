'use strict';

const fs = require('node:fs');
const { spawn } = require('node:child_process');

// Supported MCP protocol versions ordered newest-widely-adopted to legacy fallback.
// Critically, we do NOT send an unknown future version or an unsolicited
// MCP-Protocol-Version header on the initial `initialize` call (which caused HTTP 400).
const PROTOCOL_VERSIONS = ['2025-03-26', '2024-11-05'];
const CLIENT_INFO = { name: 'Orqen', version: '1.0.0' };
const MAX_BODY = 1024 * 1024;
const MAX_PAGES = 16;

function redactSecrets(text) {
  if (!text) return '';
  return String(text)
    .replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]{6,}/gi, '$1[REDACTED]')
    .replace(/((?:api[_-]?key|token|secret|authorization)["'\s:=]+)[^\s"',}\]]{6,}/gi, '$1[REDACTED]')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 240);
}

function summarizeHttpError(status, bodyText) {
  const cleaned = redactSecrets(bodyText);
  if (!cleaned) return `The MCP server returned HTTP ${status}.`;
  try {
    const parsed = JSON.parse(bodyText);
    const detail = parsed?.error?.message || parsed?.message || parsed?.detail || parsed?.error;
    if (typeof detail === 'string' && detail.trim()) {
      return `HTTP ${status}: ${redactSecrets(detail)}`;
    }
  } catch {}
  return `HTTP ${status}: ${cleaned}`;
}

// An authentication failure never proves the transport is wrong. Retrying the
// same credentials over another transport only hides the real problem, so these
// errors are rethrown instead of falling back.
function isAuthFailure(err) {
  if (!err) return false;
  if (err.httpStatus === 401 || err.httpStatus === 403) return true;
  if (err.httpStatus !== 400) return false;
  return /authoriz|authenticat|credential|token|bearer|api[_-]?key|unauthorized|forbidden/i.test(
    String(err.message || ''),
  );
}

// Describes how the request authenticates without ever echoing the secret.
function describeAuthStatus(config) {
  const headers = config && config.headers ? config.headers : {};
  let value = null;
  for (const key of Object.keys(headers)) {
    if (key.toLowerCase() === 'authorization') value = String(headers[key] || '');
  }
  if (!value) return 'none';
  return /^bearer\s+/i.test(value) ? 'bearer' : 'custom';
}

async function readLimitedText(response) {
  const reader = response.body?.getReader?.();
  if (!reader) return '';
  const chunks = [];
  let total = 0;
  try {
    while (total < MAX_BODY) {
      const { value, done } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BODY) break;
      chunks.push(Buffer.from(value));
    }
  } finally {
    await reader.cancel().catch(() => {});
  }
  return Buffer.concat(chunks).toString('utf8');
}

async function readSseJsonMessage(response, id, signal) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let dataLines = [];
  let total = 0;

  function flushEvent() {
    if (!dataLines.length) return null;
    const payload = dataLines.join('\n').trim();
    dataLines = [];
    if (!payload) return null;
    try {
      const msg = JSON.parse(payload);
      if (msg && msg.id === id) return msg;
    } catch {}
    return null;
  }

  try {
    while (true) {
      if (signal?.aborted) throw new Error('The MCP connection timed out.');
      const { value, done } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BODY) throw new Error('The MCP response was too large.');
      buffer += decoder.decode(value, { stream: true });
      const lines = buffer.split(/\r?\n/);
      buffer = lines.pop() ?? '';
      for (const line of lines) {
        if (!line) {
          const found = flushEvent();
          if (found) return found;
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trimStart());
        }
      }
    }
    const found = flushEvent();
    if (found) return found;
    throw new Error('The MCP server closed the event stream before replying.');
  } finally {
    await reader.cancel().catch(() => {});
  }
}

function buildBaseHeaders(configHeaders) {
  const headers = {};
  for (const [k, v] of Object.entries(configHeaders || {})) {
    if (typeof v === 'string') headers[k] = v;
  }
  return headers;
}

function createStreamableHttpClient(url, configHeaders, signal) {
  let sessionId = null;
  let negotiatedProtocol = null;

  async function request(payload, expectReply) {
    const headers = buildBaseHeaders(configHeaders);
    headers['Content-Type'] = 'application/json';
    headers['Accept'] = 'application/json, text/event-stream';
    if (sessionId) headers['Mcp-Session-Id'] = sessionId;
    // Per MCP Streamable HTTP spec, only send MCP-Protocol-Version after initialize negotiates it.
    if (negotiatedProtocol && payload.method !== 'initialize') {
      headers['MCP-Protocol-Version'] = negotiatedProtocol;
    }

    const response = await fetch(url, {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
      redirect: 'follow',
      signal,
    });

    const returnedSession = response.headers.get('mcp-session-id');
    if (returnedSession) sessionId = returnedSession;

    if (!response.ok) {
      const bodyText = await readLimitedText(response);
      const err = new Error(summarizeHttpError(response.status, bodyText));
      err.httpStatus = response.status;
      err.bodyText = bodyText;
      throw err;
    }

    if (!expectReply) {
      await response.body?.cancel?.().catch(() => {});
      return null;
    }

    const contentType = (response.headers.get('content-type') || '').toLowerCase();
    if (contentType.includes('text/event-stream')) {
      return readSseJsonMessage(response, payload.id, signal);
    }

    const text = await readLimitedText(response);
    if (!text.trim()) throw new Error('The MCP server returned an empty response.');
    let parsed;
    try {
      parsed = JSON.parse(text);
    } catch {
      throw new Error(`The MCP server returned non-JSON data: ${redactSecrets(text)}`);
    }
    if (Array.isArray(parsed)) {
      const match = parsed.find((item) => item && item.id === payload.id);
      if (!match) throw new Error('The MCP server batch response did not include the request id.');
      return match;
    }
    return parsed;
  }

  return {
    transportName: 'streamable-http',
    setProtocol(version) {
      negotiatedProtocol = version;
    },
    request,
    async close() {},
  };
}

async function createLegacySseClient(url, configHeaders, signal) {
  const headers = buildBaseHeaders(configHeaders);
  headers['Accept'] = 'text/event-stream';
  headers['Cache-Control'] = 'no-cache';

  const sseController = new AbortController();
  const onAbort = () => sseController.abort();
  signal.addEventListener('abort', onAbort, { once: true });

  const response = await fetch(url, {
    method: 'GET',
    headers,
    redirect: 'follow',
    signal: sseController.signal,
  });

  if (!response.ok) {
    const bodyText = await readLimitedText(response);
    const err = new Error(summarizeHttpError(response.status, bodyText));
    err.httpStatus = response.status;
    throw err;
  }

  const contentType = (response.headers.get('content-type') || '').toLowerCase();
  if (!contentType.includes('text/event-stream')) {
    const bodyText = await readLimitedText(response);
    throw new Error(`Expected text/event-stream for Legacy SSE, got '${contentType || 'unknown'}' (${redactSecrets(bodyText)})`);
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  const pending = new Map();
  let postEndpoint = null;
  let endpointResolve;
  let endpointReject;
  const endpointPromise = new Promise((resolve, reject) => {
    endpointResolve = resolve;
    endpointReject = reject;
  });

  let streamError = null;
  let sseDone = false;

  (async () => {
    let buffer = '';
    let eventName = 'message';
    let dataLines = [];

    function dispatch() {
      if (!dataLines.length) return;
      const data = dataLines.join('\n').trim();
      dataLines = [];
      const currentEvent = eventName;
      eventName = 'message';

      if (currentEvent === 'endpoint' && !postEndpoint && data) {
        try {
          postEndpoint = new URL(data, response.url || url).toString();
          endpointResolve(postEndpoint);
        } catch (err) {
          endpointReject(new Error(`Invalid SSE endpoint URL: ${redactSecrets(data)}`));
        }
        return;
      }

      try {
        const msg = JSON.parse(data);
        if (msg && msg.id !== undefined && pending.has(msg.id)) {
          const resolver = pending.get(msg.id);
          pending.delete(msg.id);
          resolver.resolve(msg);
        }
      } catch {}
    }

    try {
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const lines = buffer.split(/\r?\n/);
        buffer = lines.pop() ?? '';
        for (const line of lines) {
          if (!line) {
            dispatch();
          } else if (line.startsWith('event:')) {
            eventName = line.slice(6).trim();
          } else if (line.startsWith('data:')) {
            dataLines.push(line.slice(5).trimStart());
          }
        }
      }
      dispatch();
    } catch (err) {
      streamError = err;
    } finally {
      sseDone = true;
      if (!postEndpoint) {
        endpointReject(streamError || new Error('SSE stream ended before advertising an endpoint.'));
      }
      for (const [, p] of pending) {
        p.reject(streamError || new Error('SSE stream closed before response arrived.'));
      }
      pending.clear();
    }
  })();

  const resolvedEndpoint = await Promise.race([
    endpointPromise,
    new Promise((_, reject) => setTimeout(() => reject(new Error('Timed out waiting for Legacy SSE endpoint event.')), 8000)),
  ]);

  return {
    transportName: 'sse',
    setProtocol() {},
    async request(payload, expectReply) {
      let waiter = null;
      if (expectReply) {
        waiter = new Promise((resolve, reject) => {
          pending.set(payload.id, { resolve, reject });
        });
      }

      const postHeaders = buildBaseHeaders(configHeaders);
      postHeaders['Content-Type'] = 'application/json';
      postHeaders['Accept'] = 'application/json, text/event-stream';

      const postResponse = await fetch(resolvedEndpoint, {
        method: 'POST',
        headers: postHeaders,
        body: JSON.stringify(payload),
        redirect: 'follow',
        signal,
      });

      if (!postResponse.ok) {
        if (expectReply) pending.delete(payload.id);
        const bodyText = await readLimitedText(postResponse);
        const err = new Error(summarizeHttpError(postResponse.status, bodyText));
        err.httpStatus = postResponse.status;
        throw err;
      }

      if (!expectReply) {
        await postResponse.body?.cancel?.().catch(() => {});
        return null;
      }

      // Some SSE servers reply inline on HTTP 200 with JSON instead of pushing over SSE.
      const ct = (postResponse.headers.get('content-type') || '').toLowerCase();
      if (postResponse.status === 200 && ct.includes('application/json')) {
        const text = await readLimitedText(postResponse);
        if (text.trim()) {
          try {
            const parsed = JSON.parse(text);
            if (parsed && parsed.id === payload.id) {
              pending.delete(payload.id);
              return parsed;
            }
          } catch {}
        }
      } else {
        await postResponse.body?.cancel?.().catch(() => {});
      }

      if (sseDone && pending.has(payload.id)) {
        pending.delete(payload.id);
        throw streamError || new Error('SSE stream closed before reply.');
      }
      return waiter;
    },
    async close() {
      signal.removeEventListener('abort', onAbort);
      sseController.abort();
      await reader.cancel().catch(() => {});
    },
  };
}

function createStdioClient(config) {
  const child = spawn(config.command, config.args || [], {
    cwd: config.cwd || process.cwd(),
    env: { ...process.env, ...(config.env || {}) },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  let buffer = '';
  let stderrTail = '';
  const pending = new Map();

  function failAll(error) {
    for (const reject of pending.values()) reject(error);
    pending.clear();
  }

  child.on('error', (error) => failAll(new Error(`Could not start stdio command: ${error.message}`)));
  child.on('exit', (code) => {
    const hint = stderrTail ? ` (${redactSecrets(stderrTail)})` : '';
    failAll(new Error(`The MCP process exited with code ${code}${hint}.`));
  });
  child.stderr.setEncoding('utf8');
  child.stderr.on('data', (chunk) => {
    stderrTail = (stderrTail + chunk).slice(-400);
  });
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk) => {
    buffer += chunk;
    const lines = buffer.split('\n');
    buffer = lines.pop() ?? '';
    for (const line of lines) {
      if (!line.trim()) continue;
      try {
        const message = JSON.parse(line);
        const resolve = pending.get(message.id);
        if (resolve) {
          pending.delete(message.id);
          resolve(message);
        }
      } catch {}
    }
  });

  return {
    transportName: 'stdio',
    setProtocol() {},
    request(payload, expectReply) {
      return new Promise((resolve, reject) => {
        if (expectReply) {
          pending.set(payload.id, (message) => {
            if (message instanceof Error) reject(message);
            else resolve(message);
          });
        }
        child.stdin.write(`${JSON.stringify(payload)}\n`, (error) => {
          if (error) {
            pending.delete(payload.id);
            reject(error);
          } else if (!expectReply) {
            resolve(null);
          }
        });
      });
    },
    async close() {
      child.stdin.end();
      child.kill('SIGTERM');
    },
  };
}

async function initializeAndDiscover(client) {
  let id = 1;
  async function rpc(method, params) {
    const reply = await client.request({ jsonrpc: '2.0', id: id++, method, params }, true);
    if (!reply) throw new Error(`No response received for ${method}.`);
    if (reply.error) {
      const msg = reply.error.message || JSON.stringify(reply.error);
      const err = new Error(redactSecrets(msg));
      err.rpcCode = reply.error.code;
      throw err;
    }
    return reply.result || {};
  }

  // Protocol version negotiation: try newest widely adopted first, fall back on HTTP 400 / invalid params
  let initResult = null;
  let lastInitError = null;
  for (const version of PROTOCOL_VERSIONS) {
    try {
      initResult = await rpc('initialize', {
        protocolVersion: version,
        capabilities: {},
        clientInfo: CLIENT_INFO,
      });
      const negotiated = initResult.protocolVersion || version;
      client.setProtocol(negotiated);
      initResult._negotiatedVersion = negotiated;
      break;
    } catch (err) {
      lastInitError = err;
      const retryable = err.httpStatus === 400 || err.rpcCode === -32602;
      if (!retryable) throw err;
    }
  }
  if (!initResult) throw lastInitError || new Error('MCP initialize failed.');

  // Best-effort notifications/initialized (some minimal servers return 202/204/404/405)
  try {
    await client.request({ jsonrpc: '2.0', method: 'notifications/initialized' }, false);
  } catch {}

  const capabilities = [];
  const caps = initResult.capabilities || {};
  if (caps.tools !== undefined) capabilities.push('tools');
  if (caps.resources !== undefined) capabilities.push('resources');
  if (caps.prompts !== undefined) capabilities.push('prompts');

  async function collectPaginated(method, fieldName, nameKey) {
    const items = [];
    let cursor;
    for (let page = 0; page < MAX_PAGES; page++) {
      const pageResult = await rpc(method, cursor ? { cursor } : {});
      for (const entry of pageResult[fieldName] || []) {
        if (entry && typeof entry[nameKey] === 'string') {
          items.push(entry[nameKey]);
        }
      }
      if (!pageResult.nextCursor) break;
      cursor = pageResult.nextCursor;
    }
    return items;
  }

  let tools = [];
  try {
    tools = await collectPaginated('tools/list', 'tools', 'name');
  } catch (err) {
    // Only fail if server advertised tools or has no other capabilities
    if (caps.tools !== undefined || (caps.resources === undefined && caps.prompts === undefined)) {
      throw err;
    }
  }

  let resources = [];
  if (caps.resources !== undefined) {
    try {
      resources = await collectPaginated('resources/list', 'resources', 'name');
    } catch {}
  }

  let prompts = [];
  if (caps.prompts !== undefined) {
    try {
      prompts = await collectPaginated('prompts/list', 'prompts', 'name');
    } catch {}
  }

  return {
    tools,
    resources,
    prompts,
    transport: client.transportName,
    protocolVersion: initResult._negotiatedVersion || '',
    serverName: initResult.serverInfo?.name || '',
    capabilities,
  };
}

async function runRemote(config, signal) {
  const url = config.url || config.serverUrl;
  const requestedType = (config.type || 'auto').toLowerCase();
  const looksLikeSsePath = /\/sse\/?(\?.*)?$/i.test(url);

  if (requestedType === 'sse' || requestedType === 'http-sse') {
    const sseClient = await createLegacySseClient(url, config.headers, signal);
    try {
      return await initializeAndDiscover(sseClient);
    } finally {
      await sseClient.close();
    }
  }

  if (requestedType === 'http' || requestedType === 'streamable-http') {
    const httpClient = createStreamableHttpClient(url, config.headers, signal);
    try {
      return await initializeAndDiscover(httpClient);
    } catch (httpErr) {
      // If an explicit HTTP endpoint rejects POST with 405/406 or 400 on /sse path, try Legacy SSE before giving up
      if (!isAuthFailure(httpErr) &&
          (httpErr.httpStatus === 405 || httpErr.httpStatus === 406 ||
           (httpErr.httpStatus === 400 && looksLikeSsePath))) {
        try {
          const sseClient = await createLegacySseClient(url, config.headers, signal);
          try {
            return await initializeAndDiscover(sseClient);
          } finally {
            await sseClient.close();
          }
        } catch {}
      }
      throw httpErr;
    } finally {
      await httpClient.close();
    }
  }

  // AUTO mode: try Streamable HTTP first (unless path clearly ends with /sse), then Legacy HTTP+SSE
  const order = looksLikeSsePath ? ['sse', 'http'] : ['http', 'sse'];
  let firstError = null;
  for (const candidate of order) {
    let client = null;
    try {
      client = candidate === 'sse'
        ? await createLegacySseClient(url, config.headers, signal)
        : createStreamableHttpClient(url, config.headers, signal);
      return await initializeAndDiscover(client);
    } catch (err) {
      if (!firstError) firstError = err;
      // Don't retry auth errors across transports: a rejected credential must be
      // reported as such, never masked by a fallback attempt.
      if (isAuthFailure(err)) throw err;
    } finally {
      if (client) await client.close().catch(() => {});
    }
  }
  throw firstError || new Error('Could not connect to the MCP server.');
}

async function main() {
  const config = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 22_000);
  try {
    let report;
    if (config.command && !config.url && !config.serverUrl) {
      const stdioClient = createStdioClient(config);
      try {
        report = await initializeAndDiscover(stdioClient);
      } finally {
        await stdioClient.close();
      }
    } else {
      report = await runRemote(config, controller.signal);
    }
    // Derived from the configuration actually sent, independent of transport.
    report.authStatus = describeAuthStatus(config);
    process.stdout.write(`${JSON.stringify(report)}\n`);
  } finally {
    clearTimeout(timeout);
  }
}

main().catch((error) => {
  const message = error?.name === 'AbortError'
    ? 'The MCP connection timed out.'
    : (error?.message || 'MCP connection test failed.');
  process.stdout.write(`${JSON.stringify({ error: redactSecrets(message) })}\n`);
  process.exitCode = 1;
});
