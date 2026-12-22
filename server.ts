import express, { type Request, type Response } from 'express';
import { promises as dns } from 'node:dns';
import net from 'node:net';
import path from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const REPO_API_URL = 'https://api.github.com/repos/Jitu9900/courses-txt/contents';
const USER_AGENT =
  'Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36';
const REFERER = 'https://player.akamai.net.in/';
const STREAM_HEADERS: Record<string, string> = {
  Referer: REFERER,
  'User-Agent': USER_AGENT,
  Accept: '*/*',
  'Accept-Encoding': 'identity',
};

const MAX_REDIRECTS = 5;
const MAX_TEXT_BYTES = 10 * 1024 * 1024;
const MAX_MANIFEST_BYTES = 5 * 1024 * 1024;
const PORT = Number(process.env.PORT || 3000);
const HOST = '0.0.0.0';

function isPrivateIpv4(ip: string): boolean {
  const parts = ip.split('.').map((p) => Number(p));
  if (parts.length !== 4 || parts.some((p) => Number.isNaN(p) || p < 0 || p > 255)) {
    return true;
  }
  const [a, b] = parts;
  if (a === 0 || a === 10 || a === 127) return true;
  if (a === 169 && b === 254) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  if (a === 192 && b === 168) return true;
  if (a === 100 && b >= 64 && b <= 127) return true;
  if (a >= 224) return true;
  return false;
}

function isPrivateIp(address: string): boolean {
  const normalized = address.trim().toLowerCase();
  const ipVersion = net.isIP(normalized);
  if (ipVersion === 4) {
    return isPrivateIpv4(normalized);
  }
  if (ipVersion === 6) {
    if (normalized === '::1' || normalized === '::') return true;
    if (normalized.startsWith('fc') || normalized.startsWith('fd')) return true;
    if (normalized.startsWith('fe80:')) return true;
    if (normalized.startsWith('::ffff:')) {
      const mapped = normalized.slice('::ffff:'.length);
      if (net.isIP(mapped) === 4) {
        return isPrivateIpv4(mapped);
      }
    }
    return false;
  }
  return true;
}

async function validatePublicHttpUrl(rawUrl: string): Promise<URL> {
  let parsed: URL;
  try {
    parsed = new URL(rawUrl);
  } catch {
    throw new Error('Invalid URL format');
  }

  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new Error('Only HTTP and HTTPS URLs are allowed');
  }

  if (parsed.username || parsed.password) {
    throw new Error('URLs containing credentials are not allowed');
  }

  const hostname = parsed.hostname.toLowerCase().replace(/^\[|\]$/g, '');
  if (
    !hostname ||
    hostname === 'localhost' ||
    hostname.endsWith('.localhost') ||
    hostname.endsWith('.local') ||
    hostname.endsWith('.internal')
  ) {
    throw new Error('Blocked host');
  }

  if (net.isIP(hostname) !== 0) {
    if (isPrivateIp(hostname)) {
      throw new Error('Private IP addresses are not allowed');
    }
    return parsed;
  }

  const records = await dns.lookup(hostname, { all: true, verbatim: true });
  if (!records.length || records.some((r) => isPrivateIp(r.address))) {
    throw new Error('Host resolves to a restricted address');
  }

  return parsed;
}

function extractToken(rawUrl: string): string {
  const match = rawUrl.match(/edge-cache-token=([^&\s]+)/i);
  return match ? match[1] : '';
}

function appendToken(rawUrl: string, token: string): string {
  if (!token) return rawUrl;
  try {
    const u = new URL(rawUrl);
    if (!u.searchParams.has('edge-cache-token')) {
      u.searchParams.set('edge-cache-token', token);
    }
    return u.toString();
  } catch {
    return rawUrl;
  }
}

async function safeFetch(
  initialUrl: string,
  headers: Record<string, string>,
  timeoutMs = 25000,
  allowedHosts?: string[],
): Promise<{ response: globalThis.Response; finalUrl: string }> {
  let currentUrl = initialUrl;

  for (let hop = 0; hop <= MAX_REDIRECTS; hop += 1) {
    const validated = await validatePublicHttpUrl(currentUrl);
    if (allowedHosts && !allowedHosts.includes(validated.hostname.toLowerCase())) {
      throw new Error('Host is not allowed for this endpoint');
    }

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);

    try {
      const response = await fetch(validated.toString(), {
        method: 'GET',
        headers,
        redirect: 'manual',
        signal: controller.signal,
      });

      if (response.status >= 300 && response.status < 400) {
        clearTimeout(timer);
        const location = response.headers.get('location');
        if (!location) {
          throw new Error(`Redirect response (HTTP ${response.status}) missing location`);
        }
        await response.body?.cancel().catch(() => {});
        currentUrl = new URL(location, validated).toString();
        continue;
      }

      clearTimeout(timer);
      return { response, finalUrl: validated.toString() };
    } catch (err) {
      clearTimeout(timer);
      throw err;
    }
  }

  throw new Error('Too many redirects');
}

async function readTextWithLimit(response: globalThis.Response, maxBytes: number): Promise<string> {
  if (!response.body) return '';
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > maxBytes) {
      await reader.cancel().catch(() => {});
      throw new Error('Response exceeded maximum allowed size');
    }
    chunks.push(value);
  }

  const combined = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder('utf-8').decode(combined);
}

function buildHlsRewriteUrl(targetUrl: string, token: string): string {
  const cleanTarget = targetUrl.split('?')[0].toLowerCase();
  const endpoint = cleanTarget.endsWith('.m3u8') ? '/api/hls' : '/api/proxy';
  const params = new URLSearchParams({ url: targetUrl });
  if (token) params.set('token', token);
  return `${endpoint}?${params.toString()}`;
}

function rewriteM3u8(playlistText: string, baseUrl: string, token: string): string {
  return playlistText
    .split(/\r?\n/)
    .map((line) => {
      const trimmed = line.trim();
      if (!trimmed) return line;

      if (trimmed.startsWith('#')) {
        return line.replace(/URI="([^"]+)"/g, (_match, rawUri: string) => {
          try {
            const resolved = appendToken(new URL(rawUri, baseUrl).toString(), token);
            return `URI="${buildHlsRewriteUrl(resolved, token)}"`;
          } catch {
            return `URI="${rawUri}"`;
          }
        });
      }

      try {
        const resolved = appendToken(new URL(trimmed, baseUrl).toString(), token);
        return buildHlsRewriteUrl(resolved, token);
      } catch {
        return line;
      }
    })
    .join('\n');
}

function sanitizeQueryString(value: unknown): string {
  return typeof value === 'string' ? value.trim() : '';
}

async function createApp() {
  const app = express();
  app.disable('x-powered-by');

  // 1. Fetch course TXT catalogue from GitHub repository
  app.get('/api/courses', async (_req: Request, res: Response) => {
    try {
      const { response } = await safeFetch(
        REPO_API_URL,
        {
          Accept: 'application/vnd.github+json',
          'User-Agent': USER_AGENT,
        },
        20000,
        ['api.github.com'],
      );

      if (!response.ok) {
        const detail = await readTextWithLimit(response, 8192).catch(() => '');
        res.status(response.status).json({
          error: `Course service returned HTTP ${response.status}${detail ? '' : ''}`,
        });
        return;
      }

      const rawText = await readTextWithLimit(response, 2 * 1024 * 1024);
      const parsed = JSON.parse(rawText);
      if (!Array.isArray(parsed)) {
        res.status(502).json({ error: 'Unexpected catalogue response format' });
        return;
      }

      const courses = parsed
        .filter(
          (item): item is { name: string; download_url: string } =>
            item &&
            typeof item.name === 'string' &&
            typeof item.download_url === 'string' &&
            item.name.toLowerCase().endsWith('.txt') &&
            item.download_url.startsWith('https://'),
        )
        .map((item) => ({
          name: item.name,
          downloadUrl: item.download_url,
        }))
        .sort((a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase()));

      res.setHeader('Cache-Control', 'no-store');
      res.json({ courses });
    } catch (err) {
      const message = err instanceof Error ? err.message : 'Unable to fetch courses';
      res.status(502).json({ error: message });
    }
  });

  // 2. Fetch individual TXT course file
  app.get('/api/course-file', async (req: Request, res: Response) => {
    const rawUrl = sanitizeQueryString(req.query.url);
    if (!rawUrl) {
      res.status(400).json({ error: 'Missing course file URL' });
      return;
    }

    try {
      const { response } = await safeFetch(
        rawUrl,
        {
          'User-Agent': USER_AGENT,
          Accept: 'text/plain,*/*',
        },
        25000,
        ['raw.githubusercontent.com', 'gist.githubusercontent.com', 'github.com', 'objects.githubusercontent.com'],
      );

      if (!response.ok) {
        res.status(response.status).json({ error: `Course file returned HTTP ${response.status}` });
        return;
      }

      const content = await readTextWithLimit(response, MAX_TEXT_BYTES);
      res.setHeader('Content-Type', 'text/plain; charset=utf-8');
      res.setHeader('Cache-Control', 'no-store');
      res.send(content);
    } catch (err) {
      const message = err instanceof Error ? err.message : 'Unable to fetch course file';
      res.status(502).json({ error: message });
    }
  });

  // 3. HLS manifest proxy that rewrites sub-playlists, keys, and segments through this server
  app.get('/api/hls', async (req: Request, res: Response) => {
    const rawUrl = sanitizeQueryString(req.query.url);
    const providedToken = sanitizeQueryString(req.query.token);
    if (!rawUrl) {
      res.status(400).json({ error: 'Missing HLS manifest URL' });
      return;
    }

    const targetUrl = appendToken(rawUrl, providedToken);
    try {
      const { response, finalUrl } = await safeFetch(targetUrl, STREAM_HEADERS, 25000);
      if (!response.ok) {
        res.status(response.status).json({
          error: `Stream server returned HTTP ${response.status}. Link may have expired or access may be restricted.`,
        });
        return;
      }

      const text = await readTextWithLimit(response, MAX_MANIFEST_BYTES);
      const effectiveToken = extractToken(finalUrl) || providedToken || extractToken(rawUrl);
      const rewritten = rewriteM3u8(text, finalUrl, effectiveToken);

      res.setHeader('Content-Type', 'application/vnd.apple.mpegurl; charset=utf-8');
      res.setHeader('Cache-Control', 'no-store');
      res.send(rewritten);
    } catch (err) {
      const message = err instanceof Error ? err.message : 'Unable to load HLS playlist';
      res.status(502).json({ error: message });
    }
  });

  // 4. Streaming media & PDF proxy (supports Range requests for MP4 seeking)
  app.get('/api/proxy', async (req: Request, res: Response) => {
    const rawUrl = sanitizeQueryString(req.query.url);
    const providedToken = sanitizeQueryString(req.query.token);
    if (!rawUrl) {
      res.status(400).json({ error: 'Missing media URL' });
      return;
    }

    const targetUrl = appendToken(rawUrl, providedToken);
    const headers: Record<string, string> = { ...STREAM_HEADERS };
    const rangeHeader = req.headers.range;
    if (typeof rangeHeader === 'string' && rangeHeader.trim()) {
      headers.Range = rangeHeader;
    }

    try {
      const { response } = await safeFetch(targetUrl, headers, 30000);
      if (!response.ok && response.status !== 206) {
        await response.body?.cancel().catch(() => {});
        res.status(response.status).json({
          error: `Media server returned HTTP ${response.status}. Link may have expired or access may be restricted.`,
        });
        return;
      }

      const passHeaders = [
        'content-type',
        'content-length',
        'content-range',
        'accept-ranges',
        'last-modified',
        'etag',
      ];
      for (const key of passHeaders) {
        const value = response.headers.get(key);
        if (value) {
          res.setHeader(key, value);
        }
      }
      res.setHeader('Cache-Control', 'no-store');
      res.status(response.status);

      if (!response.body) {
        res.end();
        return;
      }

      const nodeStream = Readable.fromWeb(response.body as unknown as import('node:stream/web').ReadableStream);
      const onClose = () => {
        if (!res.writableEnded) {
          nodeStream.destroy();
        }
      };
      req.on('close', onClose);
      try {
        await pipeline(nodeStream, res);
      } catch {
        // Client aborted stream or connection closed early
      } finally {
        req.off('close', onClose);
      }
    } catch (err) {
      if (!res.headersSent) {
        const message = err instanceof Error ? err.message : 'Unable to stream media';
        res.status(502).json({ error: message });
      }
    }
  });

  if (process.env.NODE_ENV === 'production') {
    const distDir = path.resolve(__dirname, 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  } else {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: {
        middlewareMode: true,
        allowedHosts: true,
      },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  }

  app.listen(PORT, HOST, () => {
    console.log(`JRS Mantra server listening on http://${HOST}:${PORT}`);
  });
}

createApp().catch((err) => {
  console.error('Failed to start server:', err);
  process.exit(1);
});
