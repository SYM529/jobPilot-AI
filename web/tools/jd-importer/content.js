/**
 * JobPilot JD 一键导入（content script，MV3）
 *
 * 在招聘网站职位详情页注入一个悬浮按钮，点击后：
 *   1) 按站点规则 + 通用回退，抓取 职位名/公司/地点/薪资/JD；
 *   2) 打开 https://localhost/jobs?import=<json>，由 JobPilot 前端预填表单。
 *
 * 诚实边界：只是“帮你复制页面上的公开信息”，不登录、不调用招聘平台接口、
 * 不自动投递；抓取结果由用户在 JobPilot 里核对后保存。
 */
(function () {
  'use strict'

  if (window.top !== window) return

  // 只在职位详情页注入按钮：BOSS 列表页/搜索页的右侧预览 DOM 结构不同，
  // 通用回退会误抓整页导航或列表，因此仅在 /job_detail/ 页面提供导入。
  if (!/job_detail/.test(location.href)) return

  const TARGET = 'https://localhost/jobs'

  // ---------- 工具 ----------
  function text(el) {
    if (!el) return ''
    if (el.innerText) return el.innerText.replace(/\s+/g, ' ').trim()
    if (el.textContent) return el.textContent.replace(/\s+/g, ' ').trim()
    const aria = el.getAttribute('aria-label')
    if (aria) return aria.trim()
    const img = el.querySelector('img')
    if (img && img.alt) return img.alt.trim()
    return ''
  }

  function pick(selectors, keepLines) {
    for (const sel of selectors) {
      const el = document.querySelector(sel)
      const t = keepLines ? textBlock(el) : text(el)
      if (t) return t
    }
    return ''
  }

  // 多行文本：保留换行结构，只压行内空格和多余空行（用于 JD）
  function textBlock(el) {
    if (!el) return ''
    const raw = el.innerText || el.textContent || ''
    return raw
      .replace(/[ \t]+/g, ' ')
      .replace(/[ \t]*\n[ \t]*/g, '\n')
      .replace(/\n{3,}/g, '\n\n')
      .trim()
  }

  function clip(value, max) {
    if (!value) return ''
    return value.length > max ? value.slice(0, max) : value
  }

  // ---------- 站点规则 ----------
  function rulesFor(host) {
    if (host.includes('zhipin.com')) {
      return {
        platform: 'boss',
        title: ['.job-name', '.name h1', 'h1', 'meta[property="og:title"]'],
        company: ['a[href*="/gongsi/"][href$=".html"]:not([href*="/gongsi/job/"])', 'a[ka^="job-detail-company"]', 'meta[property="og:site_name"]'],
        salary: ['.salary', '.job-salary', '.job-primary .salary'],
        location: ['.text-city', '.job-area', '.location-address', '.job-primary .info-primary p'],
        jd: ['.job-sec-text']
      }
    }
    if (host.includes('lagou.com')) {
      return {
        platform: 'lagou',
        title: ['.job-name', 'h1', 'meta[property="og:title"]'],
        company: ['.company', '.company-name', 'meta[property="og:site_name"]'],
        salary: ['.salary', '.job_request .salary'],
        location: ['.position-address', '.job_request span', '.address'],
        jd: ['.job-detail', '.job_bt', '[class*="job-detail"]']
      }
    }
    if (host.includes('liepin.com')) {
      return {
        platform: 'liepin',
        title: ['.name-box h1', 'h1', 'meta[property="og:title"]'],
        company: ['.company-info .name', '.company-name', 'meta[property="og:site_name"]'],
        salary: ['.salary-box', '.job-salary'],
        location: ['.basic-infor', '.location', '.job-location'],
        jd: ['.content-word', '.job-description', '[class*="job-description"]']
      }
    }
    if (host.includes('51job.com')) {
      return {
        platform: '51job',
        title: ['h1', '.t1', 'meta[property="og:title"]'],
        company: ['.cname', '.cn', 'meta[property="og:site_name"]'],
        salary: ['.sal', '.salary'],
        location: ['.lname', '.location'],
        jd: ['.bmsg', '.job_msg', '[class*="job_msg"]']
      }
    }
    if (host.includes('zhaopin.com')) {
      return {
        platform: 'zhaopin',
        title: ['.name h1', 'h1', 'meta[property="og:title"]'],
        company: ['.company-name', 'meta[property="og:site_name"]'],
        salary: ['.salary'],
        location: ['.location', '.job-location'],
        jd: ['.describtion', '.job-description', '[class*="description"]']
      }
    }
    return {
      platform: 'web',
      title: ['h1', 'meta[property="og:title"]'],
      company: ['meta[property="og:site_name"]'],
      salary: [],
      location: [],
      jd: ['article', 'main']
    }
  }

  // 从 og:title / document.title 回退拆分（常见格式：职位名-公司名-站点名）
  function parseTitleFallback(title) {
    if (!title) return { title: '', company: '' }
    const parts = title.split(/[-–—|_·]/).map((s) => s.trim()).filter(Boolean)
    if (parts.length >= 2) {
      return { title: parts[0], company: parts[1] }
    }
    return { title: parts[0] || '', company: '' }
  }

  // JD 回退：按“岗位职责/任职要求”等关键字评分定位正文块，避免抓整页或列表
  function fallbackJd() {
    const markers = ['岗位职责', '任职要求', '职位描述', '岗位要求', 'Responsibilities', 'Job Description']
    const nodes = document.querySelectorAll('div, section')
    let best = ''
    let bestScore = -1

    for (let i = 0; i < nodes.length; i++) {
      const el = nodes[i]
      if (el.children.length > 30) continue
      const t = textBlock(el)
      if (!t || t.length < 40 || t.length > 100000) continue
      let score = 0
      for (const m of markers) {
        if (t.includes(m)) score += 1
      }
      if (score === 0) continue
      // 命中关键字越多越优先；同分时取更完整的正文
      if (score > bestScore || (score === bestScore && t.length > best.length)) {
        bestScore = score
        best = t
      }
    }
    if (best) return clip(best, 200000)

    // 终极回退：最长叶子文本块
    let longest = ''
    for (let i = 0; i < nodes.length; i++) {
      const el = nodes[i]
      if (el.children.length > 12) continue
      const t = textBlock(el)
      if (t.length > longest.length) longest = t
      if (longest.length > 4000) break
    }
    return clip(longest, 200000)
  }

  function collect() {
    const rules = rulesFor(location.hostname)
    let title = pick(rules.title)
    let company = pick(rules.company)
    let jd = pick(rules.jd, true)

    if (!title || !company) {
      const meta = document.querySelector('meta[property="og:title"]')
      const fb = parseTitleFallback(meta ? meta.content : document.title)
      if (!title) title = fb.title
      if (!company) company = fb.company
    }
    if (!jd || jd.length < 40) jd = fallbackJd()

    // 清理公司名：BOSS 的图片 alt / 标题回退常带“招聘”后缀
    company = company.replace(/招聘$/, '').trim()

    const salary = pick(rules.salary)
    const locationText = pick(rules.location)

    return {
      title: clip(title, 255),
      company: clip(company, 255),
      location: clip(locationText, 255),
      salaryText: clip(salary, 255),
      jdText: clip(jd, 200000),
      sourcePlatform: rules.platform,
      sourceUrl: location.href.slice(0, 1024)
    }
  }

  function openTab(data) {
    const q = encodeURIComponent(JSON.stringify(data))
    // 用 hash 传数据：hash 不随请求发给服务器，避免超长 URL 被 Nginx 拒绝（414）
    const a = document.createElement('a')
    a.href = TARGET + '#import=' + q
    a.target = '_blank'
    a.rel = 'noopener'
    document.body.appendChild(a)
    a.click()
    a.remove()
  }

  function importNow() {
    const data = collect()
    // 优先走后台 tabs.create（不受弹窗拦截）；扩展环境异常时回退到链接打开
    try {
      chrome.runtime.sendMessage({ type: 'import', data: data }, (resp) => {
        if (chrome.runtime.lastError || !resp || !resp.ok) {
          openTab(data)
        }
      })
    } catch (error) {
      openTab(data)
    }
  }

  // ---------- 注入悬浮按钮 ----------
  const btn = document.createElement('button')
  btn.type = 'button'
  btn.textContent = '导入 JobPilot'
  btn.style.cssText = [
    'position:fixed',
    'top:140px',
    'right:16px',
    'z-index:2147483647',
    'padding:10px 16px',
    'border:none',
    'border-radius:20px',
    'background:#409eff',
    'color:#fff',
    'font-size:14px',
    'font-family:sans-serif',
    'cursor:pointer',
    'box-shadow:0 2px 10px rgba(0,0,0,.25)'
  ].join(';')
  btn.addEventListener('click', importNow)
  document.documentElement.appendChild(btn)
})()
