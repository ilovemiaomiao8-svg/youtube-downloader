const DEFAULT_SETTINGS = {
  port: 16890,
  token: "",
  interceptDownloads: false,
  minInterceptMb: 10
};

const statusBadge = document.getElementById("statusBadge");
const urlInput = document.getElementById("urlInput");
const actionMsg = document.getElementById("actionMsg");
const taskList = document.getElementById("taskList");
const portInput = document.getElementById("portInput");
const tokenInput = document.getElementById("tokenInput");
const interceptCheck = document.getElementById("interceptCheck");
const minMbInput = document.getElementById("minMbInput");

function sendRpc(path, method = "GET", body = null) {
  return new Promise((resolve, reject) => {
    chrome.runtime.sendMessage({ type: "RPC", path, method, body }, (res) => {
      if (chrome.runtime.lastError) {
        reject(new Error(chrome.runtime.lastError.message));
        return;
      }
      if (!res || !res.ok) {
        reject(new Error((res && res.error) || "RPC failed"));
        return;
      }
      resolve(res.data);
    });
  });
}

async function loadSettings() {
  const cfg = { ...DEFAULT_SETTINGS, ...(await chrome.storage.local.get(DEFAULT_SETTINGS)) };
  portInput.value = cfg.port;
  tokenInput.value = cfg.token;
  interceptCheck.checked = Boolean(cfg.interceptDownloads);
  minMbInput.value = cfg.minInterceptMb;
}

async function refreshState() {
  try {
    const health = await sendRpc("/api/v1/health");
    statusBadge.textContent = `Connected v${health.version}`;
    statusBadge.className = "badge badge-ok";
    const listRes = await sendRpc("/api/v1/tasks");
    renderTasks(listRes.tasks || []);
  } catch (err) {
    statusBadge.textContent = "Disconnected";
    statusBadge.className = "badge badge-err";
    taskList.innerHTML = `<div class="sub">${escapeHtml(err.message)}</div>`;
  }
}

function renderTasks(tasks) {
  if (!tasks.length) {
    taskList.innerHTML = `<div class="sub">No tasks in queue.</div>`;
    return;
  }
  taskList.innerHTML = tasks.slice(0, 8).map((t) => {
    const pct = Math.max(0, Math.min(100, Number(t.progressPercent) || 0));
    return `
      <div class="task-item">
        <div class="task-title" title="${escapeHtml(t.title)}">${escapeHtml(t.title)}</div>
        <div class="task-meta">
          <span>${escapeHtml(t.status)} · ${pct}%</span>
          <span>${escapeHtml(t.sourceType || "")}</span>
        </div>
        <div class="bar"><div class="bar-fill" style="width:${pct}%"></div></div>
      </div>`;
  }).join("");
}

function escapeHtml(s) {
  return String(s || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

document.getElementById("btnDownload").addEventListener("click", async () => {
  const url = urlInput.value.trim();
  if (!url) return;
  actionMsg.textContent = "Sending...";
  try {
    const res = await sendRpc("/api/v1/tasks", "POST", { url });
    actionMsg.textContent = `Queued: ${res.title}`;
    urlInput.value = "";
    refreshState();
  } catch (err) {
    actionMsg.textContent = `Error: ${err.message}`;
  }
});

document.getElementById("btnPushNas").addEventListener("click", async () => {
  const url = urlInput.value.trim();
  if (!url) return;
  actionMsg.textContent = "Pushing to Synology NAS...";
  try {
    const res = await sendRpc("/api/v1/nas/push", "POST", { url });
    actionMsg.textContent = `Pushed to NAS (${res.destination})`;
    urlInput.value = "";
  } catch (err) {
    actionMsg.textContent = `Error: ${err.message}`;
  }
});

document.getElementById("btnRefresh").addEventListener("click", refreshState);

document.getElementById("btnSaveCfg").addEventListener("click", async () => {
  const port = Math.max(1024, Math.min(65535, Number(portInput.value) || 16890));
  const minInterceptMb = Math.max(1, Number(minMbInput.value) || 10);
  await chrome.storage.local.set({
    port,
    token: tokenInput.value.trim(),
    interceptDownloads: interceptCheck.checked,
    minInterceptMb
  });
  actionMsg.textContent = "Settings saved.";
  refreshState();
});

// Pre-fill active tab URL if it's a video page
chrome.tabs.query({ active: true, currentWindow: true }, (tabs) => {
  if (tabs && tabs[0] && tabs[0].url && /^https?:\/\//i.test(tabs[0].url)) {
    urlInput.value = tabs[0].url;
  }
});

loadSettings().then(refreshState);
