"use strict";

const http = require("node:http");
const https = require("node:https");
const { timingSafeEqual } = require("node:crypto");

const PORT = Number(process.env.PORT || 10000);
const MAX_FILE_BYTES = 50 * 1024 * 1024;
const MAX_REQUEST_BYTES = MAX_FILE_BYTES + 256 * 1024;
const BOT_TOKEN = process.env.TELEGRAM_BOT_TOKEN || "";
const CHANNEL_ID = process.env.TELEGRAM_CHANNEL_ID || "";
const DEVICE_API_KEY = process.env.DEVICE_API_KEY || "";

function configured() {
  return Boolean(BOT_TOKEN && CHANNEL_ID && DEVICE_API_KEY.length >= 32);
}

function sendJson(response, status, payload) {
  if (response.headersSent || response.destroyed) return;
  const body = Buffer.from(JSON.stringify(payload));
  response.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": body.length,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff"
  });
  response.end(body);
}

function matchesDeviceKey(supplied) {
  if (!DEVICE_API_KEY || typeof supplied !== "string") return false;
  const expectedBuffer = Buffer.from(DEVICE_API_KEY);
  const suppliedBuffer = Buffer.from(supplied);
  return expectedBuffer.length === suppliedBuffer.length
    && timingSafeEqual(expectedBuffer, suppliedBuffer);
}

function readRequestBody(request, response) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let tooLarge = false;
    request.on("data", chunk => {
      if (tooLarge) return;
      size += chunk.length;
      if (size > MAX_REQUEST_BYTES) {
        tooLarge = true;
        chunks.length = 0;
        return;
      }
      chunks.push(chunk);
    });
    request.on("end", () => {
      if (tooLarge) {
        sendJson(response, 413, { ok: false, description: "File exceeds the Telegram Bot API 50 MiB upload limit." });
        resolve(null);
      } else {
        resolve(Buffer.concat(chunks, size));
      }
    });
    request.on("error", reject);
  });
}

function relayToTelegram(contentType, body, response) {
  const telegramRequest = https.request({
    hostname: "api.telegram.org",
    path: `/bot${BOT_TOKEN}/sendDocument`,
    method: "POST",
    headers: {
      "Content-Type": contentType,
      "Content-Length": body.length
    },
    timeout: 120_000
  }, telegramResponse => {
    const responseChunks = [];
    let responseSize = 0;
    telegramResponse.on("data", chunk => {
      responseSize += chunk.length;
      if (responseSize > 64 * 1024) {
        telegramResponse.destroy();
        sendJson(response, 502, { ok: false, description: "Telegram returned an oversized response." });
        return;
      }
      responseChunks.push(chunk);
    });
    telegramResponse.on("end", () => {
      if (response.destroyed || response.headersSent) return;
      let payload;
      try {
        payload = JSON.parse(Buffer.concat(responseChunks).toString("utf8"));
      } catch {
        sendJson(response, 502, { ok: false, description: "Telegram returned an unreadable response." });
        return;
      }
      sendJson(response, telegramResponse.statusCode || 502, payload);
    });
  });

  telegramRequest.on("timeout", () => telegramRequest.destroy(new Error("Telegram request timed out.")));
  telegramRequest.on("error", error => {
    console.error("Telegram relay failed:", error.message);
    sendJson(response, 502, { ok: false, description: "Could not reach Telegram. Try again later." });
  });
  telegramRequest.end(body);
}

const server = http.createServer(async (request, response) => {
  if (request.method === "GET" && request.url === "/health") {
    sendJson(response, 200, {
      ok: configured(),
      service: "telegram-media-backup-relay",
      message: configured() ? "Ready" : "Server environment variables are not configured."
    });
    return;
  }

  if (request.method !== "POST" || request.url !== "/upload") {
    sendJson(response, 404, { ok: false, description: "Not found." });
    return;
  }

  if (!configured()) {
    sendJson(response, 503, { ok: false, description: "Server is not configured. Check Render environment variables." });
    return;
  }

  if (!matchesDeviceKey(request.headers["x-device-key"])) {
    sendJson(response, 401, { ok: false, description: "Invalid device access key." });
    request.resume();
    return;
  }

  const contentType = request.headers["content-type"] || "";
  const boundaryMatch = /^multipart\/form-data;\s*boundary=(?:"([^"]+)"|([^;\s]+))$/i.exec(contentType);
  if (!boundaryMatch) {
    sendJson(response, 400, { ok: false, description: "Expected a multipart media upload." });
    request.resume();
    return;
  }

  try {
    const body = await readRequestBody(request, response);
    if (body === null) return;
    const boundary = boundaryMatch[1] || boundaryMatch[2];
    if (!body.includes(Buffer.from(`name="document"`))
        || body.includes(Buffer.from(`name="chat_id"`))
        || !body.includes(Buffer.from(`--${boundary}`))) {
      sendJson(response, 400, { ok: false, description: "Upload must contain a document file." });
      return;
    }

    const chatField = Buffer.from(
      `--${boundary}\r\nContent-Disposition: form-data; name="chat_id"\r\n\r\n${CHANNEL_ID}\r\n`,
      "utf8"
    );
    relayToTelegram(contentType, Buffer.concat([chatField, body]), response);
  } catch (error) {
    if (error.message !== "request too large") {
      console.error("Upload request failed:", error.message);
      sendJson(response, 400, { ok: false, description: "Could not read the upload. Try again." });
    }
  }
});

server.requestTimeout = 150_000;
server.headersTimeout = 30_000;
server.listen(PORT, "0.0.0.0", () => {
  console.log(`Backup relay listening on port ${PORT}; configuration ${configured() ? "ready" : "incomplete"}.`);
});
