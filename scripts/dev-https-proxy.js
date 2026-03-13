#!/usr/bin/env node

// HTTPS + WSS proxy for local development.
// Forwards HTTPS → shadow-cljs (HTTP :8000) for static files,
// and WSS → JVM server (WS :8001) for WebSocket connections.
//
// This is needed because browsers require HTTPS (a "secure context")
// for microphone access via getUserMedia when not on localhost.
//
// Setup (one-time):
//   brew install mkcert        # macOS
//   mkcert -install            # trust the local CA
//   mkcert localhost 192.168.x.x   # generate cert for your LAN IP
//   cp localhost+1.pem .certs/cert.pem
//   cp localhost+1-key.pem .certs/key.pem
//
// Usage: node scripts/dev-https-proxy.js
//
// See: https://web.dev/articles/how-to-use-local-https

const https = require('https');
const http = require('http');
const net = require('net');
const fs = require('fs');
const path = require('path');

const HTTPS_PORT = parseInt(process.env.HTTPS_PORT || '8443', 10);
const STATIC_PORT = parseInt(process.env.STATIC_PORT || '8000', 10);  // shadow-cljs
const WS_PORT = parseInt(process.env.WS_PORT || '8001', 10);          // JVM server
const CERT_DIR = path.join(process.cwd(), '.certs');

// Check for certificates
if (!fs.existsSync(path.join(CERT_DIR, 'cert.pem'))) {
  console.log('No certificates found. Generating self-signed cert...');
  const { execSync } = require('child_process');
  fs.mkdirSync(CERT_DIR, { recursive: true });
  execSync(
    `openssl req -x509 -newkey rsa:2048 -keyout ${CERT_DIR}/key.pem ` +
    `-out ${CERT_DIR}/cert.pem -days 365 -nodes -subj '/CN=localhost' 2>/dev/null`
  );
  console.log('Self-signed cert generated in .certs/');
  console.log('Your phone will show a security warning — tap "Advanced" → "Proceed".\n');
}

const options = {
  key: fs.readFileSync(path.join(CERT_DIR, 'key.pem')),
  cert: fs.readFileSync(path.join(CERT_DIR, 'cert.pem')),
};

// HTTPS server — proxies HTTP requests to shadow-cljs
const proxy = https.createServer(options, (req, res) => {
  // Route /ws to the JVM server, everything else to shadow-cljs
  const targetPort = req.url.startsWith('/ws') ? WS_PORT : STATIC_PORT;

  const proxyReq = http.request(
    {
      hostname: 'localhost',
      port: targetPort,
      path: req.url,
      method: req.method,
      headers: req.headers,
    },
    (proxyRes) => {
      res.writeHead(proxyRes.statusCode, proxyRes.headers);
      proxyRes.pipe(res, { end: true });
    }
  );

  proxyReq.on('error', (e) => {
    res.writeHead(502);
    res.end(`Proxy error: ${e.message}`);
  });

  req.pipe(proxyReq, { end: true });
});

// WebSocket upgrade — forward WSS connections to the JVM server (WS :8001)
// See: https://nodejs.org/api/http.html#event-upgrade
proxy.on('upgrade', (req, clientSocket, head) => {
  // Connect to the JVM WebSocket server
  const serverSocket = net.connect(WS_PORT, 'localhost', () => {
    // Send the original HTTP upgrade request to the target
    const reqLine = `${req.method} ${req.url} HTTP/${req.httpVersion}\r\n`;
    const headers = Object.entries(req.headers)
      .map(([k, v]) => `${k}: ${v}`)
      .join('\r\n');

    serverSocket.write(reqLine + headers + '\r\n\r\n');
    if (head.length > 0) {
      serverSocket.write(head);
    }

    // Pipe data bidirectionally
    serverSocket.pipe(clientSocket);
    clientSocket.pipe(serverSocket);
  });

  serverSocket.on('error', (e) => {
    console.error(`WS proxy error: ${e.message}`);
    clientSocket.end();
  });

  clientSocket.on('error', (e) => {
    console.error(`WS client error: ${e.message}`);
    serverSocket.end();
  });
});

proxy.listen(HTTPS_PORT, '0.0.0.0', () => {
  console.log(`HTTPS proxy running on https://0.0.0.0:${HTTPS_PORT}`);
  console.log(`  Static files → http://localhost:${STATIC_PORT} (shadow-cljs)`);
  console.log(`  WebSocket    → ws://localhost:${WS_PORT} (JVM server)`);
  console.log(`\nOpen on your phone: https://<your-ip>:${HTTPS_PORT}/#/record`);
  console.log(`Dashboard on desktop: https://localhost:${HTTPS_PORT}/#/dashboard\n`);
});
