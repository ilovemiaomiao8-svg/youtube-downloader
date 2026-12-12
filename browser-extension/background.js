const DEFAULT_SETTINGS = {
  port: 16890,
  token: "",
  interceptDownloads: false,
  minInterceptMb: 10
};

async function getSettings() {
  const stored = await chrome.storage.local.get(DEFAULT_SETTINGS);
  return { ...DEFAULT_SETTINGS, ...stored };
}

async function rpcRequest(path, method = "GET", body = null) {
  const cfg = await getSettings();
  if (!cfg.token || !cfg.token.trim()) {
    throw new Error("API Token not configured — open extension popup to paste token from Settings.");
  }
  const url = `http://127.0.0.1:${cfg.port}${path}`;
  const headers = {
    "Authorization": `Bearer ${cfg.token.trim()}`
  };
  const opts = { method, headers };
  if (body !== null) {
    headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body);
  }
  const resp = await fetch(url, opts);
  const data = await resp.json().catch(() => ({}));
  if (!resp.ok || data.ok === false) {
    throw new Error(data.error || `HTTP ${resp.status}`);
  }
  return data;
}

function notify(title, message) {
  chrome.notifications.create({
    type: "basic",
    iconUrl: "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
    title,
    message
  });
}

function registerContextMenus() {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: "ds-download-link",
      title: "Download with Download Studio",
      contexts: ["link", "video", "audio", "page"]
    });
    chrome.contextMenus.create({
      id: "ds-push-nas",
      title: "Push to Synology NAS (Download Station)",
      contexts: ["link", "video", "audio", "page"]
    });
  });
}

chrome.runtime.onInstalled.addListener(registerContextMenus);
chrome.runtime.onStartup.addListener(registerContextMenus);

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
  const targetUrl = info.linkUrl || info.srcUrl || info.pageUrl || (tab && tab.url) || "";
  if (!targetUrl) {
    return;
  }
  try {
    if (info.menuItemId === "ds-download-link") {
      const res = await rpcRequest("/api/v1/tasks", "POST", { url: targetUrl });
      notify("Download Studio", `Queued: ${res.title || targetUrl}`);
    } else if (info.menuItemId === "ds-push-nas") {
      const res = await rpcRequest("/api/v1/nas/push", "POST", { url: targetUrl });
      notify("Synology NAS", `Pushed to Download Station (${res.destination || "/downloads"})`);
    }
  } catch (err) {
    notify("Download Studio Error", err.message || String(err));
  }
});

// Optional automatic interception for large browser downloads
chrome.downloads.onCreated.addListener(async (item) => {
  const cfg = await getSettings();
  if (!cfg.interceptDownloads || !cfg.token) {
    return;
  }
  const url = item.finalUrl || item.url || "";
  if (!url.startsWith("http://") && !url.startsWith("https://")) {
    return;
  }
  const minBytes = Math.max(1, Number(cfg.minInterceptMb) || 10) * 1024 * 1024;
  if (item.fileSize > 0 && item.fileSize < minBytes) {
    return;
  }
  try {
    await rpcRequest("/api/v1/tasks", "POST", { url });
    chrome.downloads.cancel(item.id, () => {
      chrome.downloads.erase({ id: item.id });
    });
    notify("Download Studio", `Intercepted download: ${url}`);
  } catch (_) {
    // Desktop app not running or unreachable -> let browser proceed normally
  }
});

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (!msg || !msg.type) {
    return false;
  }
  (async () => {
    try {
      if (msg.type === "RPC") {
        const data = await rpcRequest(msg.path, msg.method || "GET", msg.body || null);
        sendResponse({ ok: true, data });
      } else {
        sendResponse({ ok: false, error: "Unknown message type" });
      }
    } catch (err) {
      sendResponse({ ok: false, error: err.message || String(err) });
    }
  })();
  return true;
});
