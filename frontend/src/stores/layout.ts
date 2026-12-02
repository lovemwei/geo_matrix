import { reactive } from 'vue'

const COLLAPSE_KEY = 'geo.sidebar.collapsed'

export interface TagView {
  path: string
  title: string
  /** 固定标签不可关闭（首页） */
  affix?: boolean
  /** 组件名，用于 keep-alive 缓存 */
  name?: string
}

export const layout = reactive({
  collapsed: localStorage.getItem(COLLAPSE_KEY) === '1',
  mobile: false,
  mobileOpen: false,
})

export const tags = reactive<{ visited: TagView[]; cached: string[] }>({
  visited: [{ path: '/workbench', title: '工作台', affix: true, name: 'WorkbenchView' }],
  cached: ['WorkbenchView'],
})

export function toggleSidebar(): void {
  if (layout.mobile) {
    layout.mobileOpen = !layout.mobileOpen
    return
  }
  layout.collapsed = !layout.collapsed
  localStorage.setItem(COLLAPSE_KEY, layout.collapsed ? '1' : '0')
}

export function addTag(view: TagView): void {
  if (!tags.visited.some((tag) => tag.path === view.path)) {
    tags.visited.push(view)
  }
  if (view.name && !tags.cached.includes(view.name)) {
    tags.cached.push(view.name)
  }
}

/** 关闭标签；若关闭的是当前页，返回应跳转的路径。 */
export function closeTag(path: string, currentPath: string): string | null {
  const index = tags.visited.findIndex((tag) => tag.path === path)
  if (index < 0 || tags.visited[index].affix) {
    return null
  }
  const isActive = path === currentPath
  const [removed] = tags.visited.splice(index, 1)
  if (removed.name) {
    tags.cached = tags.cached.filter((name) => name !== removed.name)
  }
  if (!isActive) {
    return null
  }
  const next = tags.visited[index] ?? tags.visited[index - 1] ?? tags.visited[0]
  return next ? next.path : '/workbench'
}

/** 关闭除固定标签与当前标签外的其他标签。 */
export function closeOtherTags(currentPath: string): void {
  tags.visited = tags.visited.filter((tag) => tag.affix || tag.path === currentPath)
  tags.cached = tags.visited.map((tag) => tag.name).filter((name): name is string => Boolean(name))
}

/** 关闭全部可关闭标签，保留固定标签。 */
export function closeAllTags(): void {
  tags.visited = tags.visited.filter((tag) => tag.affix)
  tags.cached = tags.visited.map((tag) => tag.name).filter((name): name is string => Boolean(name))
}

/** 刷新：把组件名移出缓存再放回，触发重新挂载。 */
export function refreshView(name: string | undefined): void {
  if (!name) return
  tags.cached = tags.cached.filter((item) => item !== name)
  window.setTimeout(() => {
    if (!tags.cached.includes(name)) {
      tags.cached.push(name)
    }
  }, 30)
}

export function resetTags(): void {
  tags.visited = [{ path: '/workbench', title: '工作台', affix: true, name: 'WorkbenchView' }]
  tags.cached = ['WorkbenchView']
}
