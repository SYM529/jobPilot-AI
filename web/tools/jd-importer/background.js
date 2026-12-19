/**
 * JobPilot JD 一键导入 — 后台服务（MV3 service worker）
 *
 * 用 chrome.tabs 打开 / 导航 JobPilot 新标签，绕过浏览器对
 * content script 中 window.open / 合成链接点击的弹窗拦截。
 * 数据放在 URL hash（#）中，不随请求发给服务器，避免超长 URL 被拒绝。
 *
 * 优先复用已打开的 localhost 标签（同站导航，登录 cookie 正常携带），
 * 没有 localhost 标签时才新建。
 */
chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (!message || message.type !== 'import' || !message.data) {
    return false
  }
  try {
    const q = encodeURIComponent(JSON.stringify(message.data))
    const url = 'https://localhost/jobs#import=' + q
    chrome.tabs.query({ url: 'https://localhost/*' }, (tabs) => {
      if (tabs && tabs.length > 0) {
        chrome.tabs.update(tabs[0].id, { url: url, active: true })
      } else {
        chrome.tabs.create({ url: url })
      }
    })
    sendResponse({ ok: true })
  } catch (error) {
    sendResponse({ ok: false, reason: String(error) })
  }
  return false
})
