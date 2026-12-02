// 管理端无头浏览器冒烟：需先启动 dev server（127.0.0.1:5173）与带 CDP 的 Chrome：
//   chrome.exe --headless=new --remote-debugging-port=9333 --user-data-dir=<临时目录> about:blank
//   node scripts/ui-smoke.mjs
// 依赖开发库中存在 admin/Admin@12345 与 operator1/Operator@123 两个账号（见 README 的初始化与成员接口）。
import { setTimeout as sleep } from 'node:timers/promises'

const CDP = 'http://127.0.0.1:9333'
const APP = 'http://127.0.0.1:5173'

const version = await (await fetch(CDP + '/json/version')).json()
const ws = new WebSocket(version.webSocketDebuggerUrl)
await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject })

let seq = 0
const pending = new Map()
const pageErrors = []
ws.onmessage = (event) => {
  const message = JSON.parse(event.data)
  if (message.method === 'Runtime.exceptionThrown') {
    pageErrors.push(String(message.params?.exceptionDetails?.exception?.description ?? message.params?.exceptionDetails?.text ?? 'unknown'))
  } else if (message.method === 'Runtime.consoleAPICalled' && message.params?.type === 'error') {
    pageErrors.push((message.params.args ?? []).map((arg) => String(arg.value ?? arg.description ?? '')).join(' '))
  }
  if (message.id && pending.has(message.id)) {
    const entry = pending.get(message.id)
    pending.delete(message.id)
    if (message.error) entry.reject(new Error(JSON.stringify(message.error)))
    else entry.resolve(message.result)
  }
}
function send(method, params = {}, sessionId) {
  return new Promise((resolve, reject) => {
    const id = ++seq
    pending.set(id, { resolve, reject })
    ws.send(JSON.stringify({ id, method, params, ...(sessionId ? { sessionId } : {}) }))
  })
}

const { targetId } = await send('Target.createTarget', { url: 'about:blank' })
const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true })
await send('Page.enable', {}, sessionId)
await send('Runtime.enable', {}, sessionId)
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false }, sessionId)

async function evaluate(expression) {
  const result = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sessionId)
  if (result.exceptionDetails) {
    throw new Error('页面脚本异常: ' + JSON.stringify(result.exceptionDetails.exception?.description ?? result.exceptionDetails))
  }
  return result.result?.value
}

const report = { steps: [], consoleErrors: [] }

async function goto(url) {
  await send('Page.navigate', { url }, sessionId)
  await sleep(1800)
}

async function waitFor(expression, label, timeout = 15000) {
  const started = Date.now()
  while (Date.now() - started < timeout) {
    if (await evaluate(expression)) return true
    await sleep(300)
  }
  report.steps.push({ step: label, ok: false, note: 'timeout' })
  return false
}

const setInputs = (selector, values) => `(() => {
  const nodes = [...document.querySelectorAll('${selector}')]
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
  const values = ${JSON.stringify(values)}
  nodes.forEach((node, index) => {
    if (values[index] === undefined) return
    setter.call(node, values[index])
    node.dispatchEvent(new Event('input', { bubbles: true }))
  })
  return nodes.length
})()`

async function clickByText(selector, text) {
  return evaluate(`(() => {
    const target = [...document.querySelectorAll('${selector}')].find((node) => node.textContent.trim() === ${JSON.stringify(text)})
    if (!target) return false
    target.click()
    return true
  })()`)
}

async function login(username, password) {
  await goto(APP + '/login')
  await waitFor("!!document.querySelector('.login-panel')", '登录页渲染')
  await evaluate(setInputs('.login-form input', [username, password]))
  await clickByText('.login-form button', '登录')
  const ok = await waitFor("location.pathname === '/workbench'", `登录 ${username}`)
  report.steps.push({ step: `login ${username}`, ok, path: await evaluate('location.pathname') })
  return ok
}

const MENU_TEXT = {
  '/workbench': '工作台', '/plans': '图文发布', '/media': '素材库',
  '/projects': '客户项目', '/members': '成员管理',
}

/** 菜单已按原站目录分层：先展开分组，再按文字点叶子。 */
async function navTo(path) {
  const label = MENU_TEXT[path] ?? ''
  await evaluate("[...document.querySelectorAll('.el-sub-menu__title')].forEach((t) => t.click())")
  await sleep(400)
  await evaluate(`(() => {
    const link = [...document.querySelectorAll('.sidebar-menu .el-menu-item')]
      .find((item) => item.textContent.includes(${JSON.stringify(label)}))
    if (link) link.click()
    return Boolean(link)
  })()`)
  await waitFor(`location.pathname.startsWith('${path}')`, `导航 ${path}`)
}

const rows = () => evaluate("[...document.querySelectorAll('.el-table__row')].map((row) => row.innerText.replace(/\\s+/g, ' ').trim())")

// ---- 管理员流程 ----
await login('admin', 'Admin@12345')
report.steps.push({ step: '工作台标题', value: await evaluate("document.querySelector('.page-title h1')?.innerText") })
report.steps.push({
  step: '顶部项目切换',
  value: await evaluate("document.querySelector('.project-switch .el-select__selected-item')?.innerText ?? document.querySelector('.project-switch')?.innerText"),
})
report.steps.push({ step: '侧栏菜单', value: await evaluate("[...document.querySelectorAll('.sidebar-menu .el-menu-item')].map((a) => a.innerText.trim())") })
report.steps.push({ step: '标签页', value: await evaluate("[...document.querySelectorAll('.tags-view .tag')].map((a) => a.innerText.trim())") })

await navTo('/projects')
await waitFor("document.querySelectorAll('.el-table__row').length > 0", '项目列表加载')
report.steps.push({ step: '管理员项目数', value: (await rows()).length })
report.steps.push({ step: '管理员项目行', value: (await rows()).slice(0, 5) })

await navTo('/members')
await waitFor("document.querySelectorAll('.el-table__row').length > 0", '成员列表加载')
report.steps.push({ step: '成员数', value: (await rows()).length })

await navTo('/plans')
await waitFor("location.pathname === '/plans'", '进入发布计划')
await sleep(1200)
report.steps.push({ step: '进入计划页后标签页', value: await evaluate("[...document.querySelectorAll('.tags-view .tag')].map((a) => a.innerText.trim())") })
report.steps.push({ step: '面包屑', value: await evaluate("document.querySelector('.breadcrumb')?.innerText.replace(/\\s+/g, ' ')") })
await waitFor("document.querySelectorAll('.el-table__row').length > 0", '计划列表加载')
report.steps.push({ step: '计划行', value: await rows() })
report.steps.push({ step: '计划页项目标题', value: await evaluate("document.querySelector('.panel-caption')?.innerText") })

// 版本历史弹窗
await evaluate("[...document.querySelectorAll('button')].find((b) => b.textContent.trim() === '版本')?.click()")
await sleep(700)
report.steps.push({ step: '版本弹窗行', value: [...(await evaluate("[...document.querySelectorAll('.el-dialog .el-table__row')].map((row) => row.innerText.replace(/\\s+/g, ' ').trim())") ?? [])] })
await evaluate("document.querySelector('.el-dialog__headerbtn')?.click()")

// 通过 UI 退出登录
await evaluate("document.querySelector('.user-chip')?.click()")
await sleep(600)
const logoutClicked = await clickByText('.el-dropdown-menu__item', '退出登录')
await waitFor("location.pathname === '/login'", '退出登录')
report.steps.push({ step: '退出登录', ok: logoutClicked, path: await evaluate('location.pathname') })

// ---- 运营流程（A01 前端）----
await login('operator1', 'Operator@123')
await navTo('/projects')
await waitFor("document.querySelectorAll('.el-table__row').length > 0", '运营项目列表加载')
report.steps.push({ step: '运营可见项目行', value: await rows() })
report.steps.push({ step: '运营侧栏菜单', value: await evaluate("[...document.querySelectorAll('.sidebar-menu .el-menu-item')].map((a) => a.innerText.trim())") })

await evaluate("location.href = '/members'")
await sleep(2000)
report.steps.push({ step: '运营访问成员管理后路径', value: await evaluate('location.pathname') })

await evaluate("location.href = '/plans'")
await sleep(2500)
report.steps.push({ step: '运营计划页行数', value: (await rows()).length })

report.steps.push({ step: '页面运行时错误', value: pageErrors })

console.log(JSON.stringify(report, null, 2))
ws.close()