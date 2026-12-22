(() => {
  const tokenKey = "private-cloud-access-token";
  const loginPanel = document.querySelector("#login-panel");
  const filesPanel = document.querySelector("#files-panel");
  const trashPanel = document.querySelector("#trash-panel");
  const loginForm = document.querySelector("#login-form");
  const loginMessage = document.querySelector("#login-message");
  const fileMessage = document.querySelector("#file-message");
  const otpRow = document.querySelector("#otp-row");
  const list = document.querySelector("#file-list");
  const breadcrumbs = document.querySelector("#breadcrumbs");
  const emptyState = document.querySelector("#empty-state");
  const sharesPanel = document.querySelector("#shares-panel");
  const trashList = document.querySelector("#trash-list");
  const trashMessage = document.querySelector("#trash-message");
  const trashEmpty = document.querySelector("#trash-empty");
  const shareList = document.querySelector("#share-list");
  const shareMessage = document.querySelector("#share-message");
  const sharesEmpty = document.querySelector("#shares-empty");
  const shareDialog = document.querySelector("#share-dialog");
  const shareForm = document.querySelector("#share-form");
  const shareDialogMessage = document.querySelector("#share-dialog-message");
  const previewDialog = document.querySelector("#preview-dialog");
  const previewFrame = document.querySelector("#file-preview");
  const previewMessage = document.querySelector("#preview-message");
  const versionsDialog = document.querySelector("#versions-dialog");
  const versionsList = document.querySelector("#versions-list");
  const versionsMessage = document.querySelector("#versions-message");
  const versionsEmpty = document.querySelector("#versions-empty");
  const logoutButton = document.querySelector("#logout");
  const path = [];
  let pendingLogin = null;
  let sharingItem = null;
  let showingSyncedFiles = false;
  let showingTrash = false;
  let previewUrl = null;

  function authHeaders(extra = {}) {
    return { ...extra, Authorization: `Bearer ${sessionStorage.getItem(tokenKey)}` };
  }

  async function api(url, options = {}) {
    const response = await fetch(url, {
      ...options,
      headers: authHeaders(options.headers || {})
    });
    const body = await response.json().catch(() => null);
    if (!response.ok || body?.success === false) {
      throw new Error(body?.message || `Yêu cầu thất bại (${response.status}).`);
    }
    return body?.data;
  }

  function showMessage(element, message, success = false) {
    element.textContent = message || "";
    element.classList.toggle("success", success);
  }

  function setAuthenticated(authenticated) {
    loginPanel.classList.toggle("hidden", authenticated);
    filesPanel.classList.toggle("hidden", !authenticated || showingTrash);
    trashPanel.classList.toggle("hidden", !authenticated || !showingTrash);
    logoutButton.classList.toggle("hidden", !authenticated);
    sharesPanel.classList.toggle("hidden", !authenticated);
  }

  async function loadTrash() {
    try {
      showMessage(trashMessage, "");
      const items = await api("/api/v1/trash");
      trashList.replaceChildren();
      trashEmpty.classList.toggle("hidden", items.length > 0);
      for (const entry of items) {
        const item = entry.metadata;
        const row = document.createElement("tr");
        const nameCell = document.createElement("td");
        nameCell.textContent = `${item.directory ? "📁" : "📄"} ${item.itemName}`;
        const typeCell = document.createElement("td");
        typeCell.textContent = item.directory ? "Thư mục" : (item.mimeType || "Tệp");
        const deletedCell = document.createElement("td");
        deletedCell.textContent = entry.deletedAt ? new Date(entry.deletedAt).toLocaleString() : "—";
        const actionsCell = document.createElement("td");
        const actions = document.createElement("div");
        actions.className = "item-actions";
        actions.append(actionButton("Khôi phục", "button-secondary", async () => {
          try {
            await api(`/api/v1/trash/${encodeURIComponent(item.itemId)}/restore`, { method: "POST" });
            await loadTrash();
          } catch (error) {
            showMessage(trashMessage, error.message);
          }
        }));
        actions.append(actionButton("Xóa vĩnh viễn", "button-danger", async () => {
          if (!confirm(`Xóa vĩnh viễn "${item.itemName}"? Không thể khôi phục sau thao tác này.`)) return;
          try {
            await api(`/api/v1/trash/${encodeURIComponent(item.itemId)}`, { method: "DELETE" });
            await loadTrash();
          } catch (error) {
            showMessage(trashMessage, error.message);
          }
        }));
        actionsCell.append(actions);
        row.append(nameCell, typeCell, deletedCell, actionsCell);
        trashList.append(row);
      }
    } catch (error) {
      showMessage(trashMessage, error.message);
    }
  }

  function formatSize(bytes) {
    if (!bytes) return "0 B";
    const units = ["B", "KB", "MB", "GB", "TB"];
    const index = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
    return `${(bytes / (1024 ** index)).toFixed(index ? 1 : 0)} ${units[index]}`;
  }

  function folderId() {
    return path.length ? path[path.length - 1].id : "";
  }

  function renderBreadcrumbs() {
    breadcrumbs.replaceChildren();
    const crumbs = [{ id: "", name: showingSyncedFiles ? "Thư mục đồng bộ" : "Tất cả tệp" }, ...path];
    crumbs.forEach((crumb, index) => {
      if (index) {
        const separator = document.createElement("span");
        separator.textContent = "/";
        breadcrumbs.append(separator);
      }
      const button = document.createElement("button");
      button.className = "crumb";
      button.type = "button";
      button.textContent = crumb.name;
      if (index === crumbs.length - 1) button.setAttribute("aria-current", "page");
      button.addEventListener("click", async () => {
        path.splice(index);
        await loadFiles();
      });
      breadcrumbs.append(button);
    });
  }

  async function loadFiles() {
    try {
      showMessage(fileMessage, "");
      renderBreadcrumbs();
      const params = new URLSearchParams();
      if (folderId()) params.set("parentId", folderId());
      if (showingSyncedFiles) params.set("source", "sync");
      const query = params.size ? `?${params}` : "";
      const items = await api(`/api/v1/files${query}`);
      list.replaceChildren();
      emptyState.classList.toggle("hidden", items.length > 0);
      for (const item of items) list.append(createRow(item));
      await loadShares();
    } catch (error) {
      showMessage(fileMessage, error.message);
    }
  }

  function createRow(item) {
    const row = document.createElement("tr");
    const nameCell = document.createElement("td");
    const name = document.createElement("button");
    name.type = "button";
    name.className = `item-name${item.directory ? "" : " file"}`;
    name.textContent = `${item.directory ? "📁" : "📄"} ${item.itemName}`;
    if (item.directory) {
      name.addEventListener("click", async () => {
        path.push({ id: item.itemId, name: item.itemName });
        await loadFiles();
      });
    } else {
      name.disabled = true;
    }
    nameCell.append(name);

    const typeCell = document.createElement("td");
    typeCell.textContent = item.directory ? "Thư mục" : (item.mimeType || "Tệp");
    const sizeCell = document.createElement("td");
    sizeCell.textContent = item.directory ? "—" : formatSize(item.fileSize);
    const updatedCell = document.createElement("td");
    updatedCell.textContent = item.lastModified ? new Date(item.lastModified).toLocaleString() : "—";
    const actionsCell = document.createElement("td");
    const actions = document.createElement("div");
    actions.className = "item-actions";
    if (!item.directory) {
      actions.append(actionButton("Tải xuống", "button-secondary", () => downloadFile(item)));
      if (isPreviewable(item.mimeType)) {
        actions.append(actionButton("Xem trước", "button-secondary", () => previewFile(item)));
      }
      actions.append(actionButton("Lịch sử", "button-secondary", () => showFileVersions(item)));
      actions.append(actionButton("Chia sẻ", "button-secondary", () => openShareDialog(item)));
    }

    if (!showingSyncedFiles) {
      actions.append(actionButton("Đổi tên", "button-quiet", () => renameItem(item)));
      actions.append(actionButton("Xóa", "button-danger", () => deleteItem(item)));
    }
    actionsCell.append(actions);
    row.append(nameCell, typeCell, sizeCell, updatedCell, actionsCell);
    return row;
  }

  function openShareDialog(item) {
    sharingItem = item;
    document.querySelector("#share-file-name").textContent = item.itemName;
    document.querySelector("#share-password").value = "";
    showMessage(shareDialogMessage, "");
    shareDialog.showModal();
  }

  async function loadShares() {
    try {
      const links = await api("/api/v1/shares");
      shareList.replaceChildren();
      sharesEmpty.classList.toggle("hidden", links.length > 0);
      for (const link of links) {
        const row = document.createElement("tr");
        const fileCell = document.createElement("td");
        fileCell.textContent = link.itemName;
        const urlCell = document.createElement("td");
        const anchor = document.createElement("a");
        anchor.href = link.shareUrl;
        anchor.textContent = link.shareUrl;
        anchor.target = "_blank";
        anchor.rel = "noopener noreferrer";
        urlCell.append(anchor);
        const permissionCell = document.createElement("td");
        permissionCell.textContent = link.permission === "VIEW_ONLY" ? "Chỉ xem" : "Tải xuống";
        const protectionCell = document.createElement("td");
        protectionCell.textContent = link.passwordProtected ? "Có mật khẩu" : "Công khai";
        const expiryCell = document.createElement("td");
        expiryCell.textContent = link.expiresAt ? new Date(link.expiresAt).toLocaleString() : "Không hết hạn";
        const actionCell = document.createElement("td");
        actionCell.append(actionButton("Thu hồi", "button-danger", () => revokeShare(link)));
        row.append(fileCell, urlCell, permissionCell, protectionCell, expiryCell, actionCell);
        shareList.append(row);
      }
      showMessage(shareMessage, "");
    } catch (error) {
      showMessage(shareMessage, error.message);
    }
  }

  async function revokeShare(link) {
    if (!confirm("Thu hồi liên kết này? Người nhận sẽ không thể truy cập tệp nữa.")) return;
    try {
      await api(`/api/v1/shares/${encodeURIComponent(link.linkId)}`, { method: "DELETE" });
      await loadShares();
      showMessage(shareMessage, "Đã thu hồi liên kết.", true);
    } catch (error) {
      showMessage(shareMessage, error.message);
    }
  }

  function actionButton(label, style, action) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = `button ${style}`;
    button.textContent = label;
    button.addEventListener("click", action);
    return button;
  }

  async function downloadFile(item) {
    try {
      showMessage(fileMessage, `Đang tải ${item.itemName}…`);
      const response = await fetch(`/api/v1/files/${encodeURIComponent(item.itemId)}/download`, {
        headers: authHeaders()
      });
      if (!response.ok) {
        const body = await response.json().catch(() => null);
        throw new Error(body?.message || "Không thể tải tệp.");
      }
      const blob = await response.blob();
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = item.itemName;
      link.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      showMessage(fileMessage, "Đã tải tệp xuống.", true);
    } catch (error) {
      showMessage(fileMessage, error.message);
    }
  }

  function isPreviewable(mimeType) {
    if (!mimeType) return false;
    const type = mimeType.toLowerCase();
    if ([
      "text/html", "application/xhtml+xml", "image/svg+xml", "text/css",
      "text/javascript", "application/javascript", "application/xml", "text/xml"
    ].includes(type)) return false;
    return type.startsWith("image/")
      || type.startsWith("video/")
      || type.startsWith("audio/")
      || type.startsWith("text/")
      || type === "application/pdf"
      || type === "application/json";
  }

  async function previewFile(item) {
    previewDialog.showModal();
    document.querySelector("#preview-title").textContent = item.itemName;
    showMessage(previewMessage, `Đang tải bản xem trước ${item.itemName}…`);
    previewFrame.removeAttribute("src");
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null;
    try {
      const response = await fetch(`/api/v1/files/${encodeURIComponent(item.itemId)}/preview`, {
        headers: authHeaders()
      });
      if (!response.ok) {
        const body = await response.json().catch(() => null);
        throw new Error(body?.message || "Không thể xem trước tệp.");
      }
      previewUrl = URL.createObjectURL(await response.blob());
      previewFrame.src = previewUrl;
      showMessage(previewMessage, "");
    } catch (error) {
      showMessage(previewMessage, error.message);
    }
  }

  async function showFileVersions(item) {
    versionsDialog.showModal();
    document.querySelector("#versions-title").textContent = `Lịch sử: ${item.itemName}`;
    versionsList.replaceChildren();
    versionsEmpty.classList.add("hidden");
    showMessage(versionsMessage, "Đang tải lịch sử phiên bản…");
    try {
      const versions = await api(`/api/v1/files/${encodeURIComponent(item.itemId)}/versions`);
      versionsEmpty.classList.toggle("hidden", versions.length > 0);
      for (const version of versions) {
        const row = document.createElement("tr");
        const versionCell = document.createElement("td");
        versionCell.textContent = `v${version.versionNumber}${version.current ? " (hiện tại)" : ""}`;
        const dateCell = document.createElement("td");
        dateCell.textContent = version.createdAt
          ? new Date(version.createdAt).toLocaleString()
          : "—";
        const sizeCell = document.createElement("td");
        sizeCell.textContent = formatSize(version.fileSize);
        const deviceCell = document.createElement("td");
        deviceCell.textContent = version.modifiedByDevice || "—";
        const actionCell = document.createElement("td");
        actionCell.append(actionButton("Tải xuống", "button-secondary", () => downloadFileVersion(item, version)));
        row.append(versionCell, dateCell, sizeCell, deviceCell, actionCell);
        versionsList.append(row);
      }
      showMessage(versionsMessage, "");
    } catch (error) {
      showMessage(versionsMessage, error.message);
    }
  }

  async function downloadFileVersion(item, version) {
    try {
      const response = await fetch(
        `/api/v1/files/${encodeURIComponent(item.itemId)}/versions/${version.versionNumber}/download`,
        { headers: authHeaders() }
      );
      if (!response.ok) {
        const body = await response.json().catch(() => null);
        throw new Error(body?.message || "Không thể tải phiên bản tệp.");
      }
      const url = URL.createObjectURL(await response.blob());
      const link = document.createElement("a");
      link.href = url;
      link.download = item.itemName;
      link.click();
      URL.revokeObjectURL(url);
    } catch (error) {
      showMessage(versionsMessage, error.message);
    }
  }

  async function renameItem(item) {
    const name = prompt("Tên mới:", item.itemName);
    if (!name || name.trim() === item.itemName) return;
    try {
      await api(`/api/v1/files/${encodeURIComponent(item.itemId)}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ name: name.trim() })
      });
      await loadFiles();
      showMessage(fileMessage, "Đã đổi tên.", true);
    } catch (error) {
      showMessage(fileMessage, error.message);
    }
  }

  async function deleteItem(item) {
    if (!confirm(`Chuyển “${item.itemName}” và nội dung bên trong vào thùng rác?`)) return;
    try {
      await api(`/api/v1/files/${encodeURIComponent(item.itemId)}`, { method: "DELETE" });
      await loadFiles();
      showMessage(fileMessage, "Đã chuyển vào thùng rác.", true);
    } catch (error) {
      showMessage(fileMessage, error.message);
    }
  }

  loginForm.addEventListener("submit", async event => {
    event.preventDefault();
    const username = document.querySelector("#username").value.trim();
    const password = document.querySelector("#password").value;
    const code = document.querySelector("#otp").value.trim();
    const newId = globalThis.crypto?.randomUUID
      ? crypto.randomUUID()
      : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
    const deviceId = sessionStorage.getItem("private-cloud-device-id") || `web-${newId}`;
    sessionStorage.setItem("private-cloud-device-id", deviceId);
    const credentials = pendingLogin || { username, password, deviceId };
    try {
      const auth = await fetch("/api/v1/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...credentials, twoFactorCode: pendingLogin ? code : null })
      }).then(async response => {
        const body = await response.json();
        if (!response.ok || !body.success) throw new Error(body.message || "Đăng nhập thất bại.");
        return body.data;
      });
      if (auth.twoFactorRequired) {
        pendingLogin = { username, password, deviceId };
        otpRow.classList.remove("hidden");
        document.querySelector("#otp").required = true;
        showMessage(loginMessage, "Nhập mã 2FA hiện tại để tiếp tục.");
        return;
      }
      sessionStorage.setItem(tokenKey, auth.accessToken);
      pendingLogin = null;
      showMessage(loginMessage, "");
      setAuthenticated(true);
      await loadFiles();
    } catch (error) {
      showMessage(loginMessage, error.message);
    }
  });

  document.querySelector("#new-folder").addEventListener("click", async () => {
    const name = prompt("Tên thư mục mới:");
    if (!name?.trim()) return;
    try {
      await api("/api/v1/files/folders", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ parentId: folderId() || null, name: name.trim() })
      });
      await loadFiles();
      showMessage(fileMessage, "Đã tạo thư mục.", true);
    } catch (error) {
      showMessage(fileMessage, error.message);
    }
  });

  const webFilesTab = document.querySelector("#web-files-tab");
  const syncedFilesTab = document.querySelector("#synced-files-tab");
  const trashTab = document.querySelector("#trash-tab");
  function setFileView(showSynced) {
    showingTrash = false;
    showingSyncedFiles = showSynced;
    path.splice(0);
    webFilesTab.classList.toggle("button-secondary", !showSynced);
    webFilesTab.classList.toggle("button-quiet", showSynced);
    webFilesTab.setAttribute("aria-pressed", String(!showSynced));
    syncedFilesTab.classList.toggle("button-secondary", showSynced);
    syncedFilesTab.classList.toggle("button-quiet", !showSynced);
    syncedFilesTab.setAttribute("aria-pressed", String(showSynced));
    trashTab.classList.remove("button-secondary");
    trashTab.classList.add("button-quiet");
    trashTab.setAttribute("aria-pressed", "false");
    filesPanel.classList.remove("hidden");
    trashPanel.classList.add("hidden");
    document.querySelector("#new-folder").classList.toggle("hidden", showSynced);
    document.querySelector(".upload-button").classList.toggle("hidden", showSynced);
    document.querySelector("#files-panel h1").textContent = showSynced ? "Thư mục đồng bộ" : "Tệp của tôi";
    emptyState.textContent = showSynced ? "Chưa có nội dung được đồng bộ từ thiết bị." : "Thư mục này chưa có tệp.";
    loadFiles();
  }
  trashTab.addEventListener("click", () => {
    showingTrash = true;
    filesPanel.classList.add("hidden");
    trashPanel.classList.remove("hidden");
    trashTab.classList.add("button-secondary");
    trashTab.classList.remove("button-quiet");
    trashTab.setAttribute("aria-pressed", "true");
    webFilesTab.classList.remove("button-secondary");
    webFilesTab.classList.add("button-quiet");
    syncedFilesTab.classList.remove("button-secondary");
    syncedFilesTab.classList.add("button-quiet");
    webFilesTab.setAttribute("aria-pressed", "false");
    syncedFilesTab.setAttribute("aria-pressed", "false");
    loadTrash();
  });
  webFilesTab.addEventListener("click", () => setFileView(false));
  syncedFilesTab.addEventListener("click", () => setFileView(true));

  document.querySelector("#upload-input").addEventListener("change", async event => {
    const files = Array.from(event.target.files || []);
    for (const file of files) {
      try {
        const query = new URLSearchParams({ name: file.name });
        if (folderId()) query.set("parentId", folderId());
        showMessage(fileMessage, `Đang tải lên ${file.name}…`);
        await api(`/api/v1/files/upload?${query}`, {
          method: "PUT",
          headers: { "Content-Type": file.type || "application/octet-stream" },
          body: file
        });
      } catch (error) {
        showMessage(fileMessage, `${file.name}: ${error.message}`);
        event.target.value = "";
        return;
      }
    }
    event.target.value = "";
    await loadFiles();
    showMessage(fileMessage, "Đã tải tệp lên.", true);
  });

  logoutButton.addEventListener("click", () => {
    sessionStorage.removeItem(tokenKey);
    pendingLogin = null;
    path.splice(0);
    setAuthenticated(false);
  });

  document.querySelector("#refresh-shares").addEventListener("click", loadShares);
  document.querySelector("#refresh-trash").addEventListener("click", loadTrash);
  document.querySelector("#preview-close").addEventListener("click", () => previewDialog.close());
  document.querySelector("#versions-close").addEventListener("click", () => versionsDialog.close());
  previewDialog.addEventListener("close", () => {
    previewFrame.removeAttribute("src");
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null;
  });
  document.querySelector("#share-cancel").addEventListener("click", () => shareDialog.close());
  shareForm.addEventListener("submit", async event => {
    event.preventDefault();
    if (!sharingItem) return;
    const expiresAt = Date.now() + Number(document.querySelector("#share-expiry").value) * 24 * 60 * 60 * 1000;
    try {
      const link = await api("/api/v1/shares", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          itemId: sharingItem.itemId,
          rawPassword: document.querySelector("#share-password").value || null,
          permission: document.querySelector("#share-permission").value,
          expiresAt
        })
      });
      shareDialog.close();
      await loadShares();
      window.prompt("Sao chép liên kết chia sẻ:", link.shareUrl);
    } catch (error) {
      showMessage(shareDialogMessage, error.message);
    }
  });

  setAuthenticated(Boolean(sessionStorage.getItem(tokenKey)));
  if (sessionStorage.getItem(tokenKey)) loadFiles();
})();
