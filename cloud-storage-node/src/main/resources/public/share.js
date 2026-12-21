(() => {
  const token = decodeURIComponent(location.pathname.split("/").pop() || "");
  const status = document.querySelector("#status");
  const form = document.querySelector("#unlock-form");
  const passwordInput = document.querySelector("#password");
  const openButton = document.querySelector("#open-file");
  const preview = document.querySelector("#preview");
  let sharePassword = "";
  let previewUrl = null;
  let fileUrl = null;
  let fileName = "shared-file";

  async function loadFile() {
    status.textContent = "Đang lấy tệp chia sẻ…";
    const headers = {};
    if (sharePassword) headers["X-Share-Password"] = sharePassword;
    const response = await fetch(`/api/v1/public-shares/${encodeURIComponent(token)}/content`, { headers });
    if (response.status === 401) {
      form.classList.remove("hidden");
      status.textContent = "Liên kết này cần mật khẩu.";
      return;
    }
    if (!response.ok) {
      const body = await response.json().catch(() => null);
      throw new Error(body?.message || `Không thể mở liên kết (${response.status}).`);
    }
    const blob = await response.blob();
    const disposition = response.headers.get("Content-Disposition") || "";
    const match = disposition.match(/filename\*=UTF-8''([^;]+)/i);
    if (match) fileName = decodeURIComponent(match[1]);
    if (fileUrl) URL.revokeObjectURL(fileUrl);
    fileUrl = URL.createObjectURL(blob);
    form.classList.add("hidden");
    if (response.headers.get("X-Share-Preview") === "true") {
      if (previewUrl) URL.revokeObjectURL(previewUrl);
      previewUrl = fileUrl;
      preview.src = previewUrl;
      preview.classList.remove("hidden");
      openButton.classList.add("hidden");
      status.textContent = "Tệp đã sẵn sàng để xem.";
    } else {
      preview.classList.add("hidden");
      openButton.classList.remove("hidden");
      status.textContent = "Tệp đã sẵn sàng.";
    }
  }

  form.addEventListener("submit", async event => {
    event.preventDefault();
    sharePassword = passwordInput.value;
    try {
      await loadFile();
    } catch (error) {
      status.textContent = error.message;
    }
  });

  openButton.addEventListener("click", () => {
    const link = document.createElement("a");
    link.href = fileUrl;
    link.download = fileName;
    link.click();
  });

  loadFile().catch(error => {
    status.textContent = error.message;
  });
  window.addEventListener("pagehide", () => {
    if (fileUrl) URL.revokeObjectURL(fileUrl);
  });
})();
