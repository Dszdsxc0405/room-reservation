export type Role = 'STUDENT' | 'STAFF' | 'ROOM_ADMIN' | 'SYSTEM_ADMIN' | 'TECHNICIAN'
export type Actor = { id: string; name: string; role: Role; kind: 'STUDENT' | 'STAFF'; roles: Role[] }
export type Seat = { id: string; label: string; powerOutlet: boolean; active: boolean }
export type Room = { id: string; name: string; department: string | null; seats: Seat[] }
export type Catalogue = { rooms: Room[]; now: string; schoolZone: string }
export type AvailableSeat = { roomId: string; seatId: string; powerOutlet: boolean }
export type Booking = {
  id: string
  roomId: string
  seatId: string
  start: string
  end: string
  status: string
  checkedInAt: string | null
  cancelReason: string | null
  violationAt: string | null
}
export type Application = {
  id: string
  applicant: string
  purpose: string
  state: string
  slot: { roomId: string; start: string; end: string }
  reason: string | null
  unavailableSeats: string[]
}
export type Repair = {
  id: string
  resource: { roomId: string; seatId?: string }
  state: string
  reporter: string
  description: string
  technician: string | null
  round: number
  escalated: boolean
  history: { action: string; actor: string; detail: string; at: string }[]
}
export type Message = { id: number; text: string; sentAt: string }

export const accounts = [
  { id: 'student', label: '学生 · 陈同学' },
  { id: 'student2', label: '学生 · 林同学' },
  { id: 'staff', label: '教职工 · 周老师' },
  { id: 'room-admin', label: '教室管理员' },
  { id: 'system-admin', label: '系统管理员' },
  { id: 'technician', label: '维修员' },
]

const labels: Record<string, string> = {
  STUDENT: '学生', STAFF: '教职工', ROOM_ADMIN: '教室管理员',
  SYSTEM_ADMIN: '系统管理员', TECHNICIAN: '维修员',
  ACTIVE: '已预约', CHECKED_IN: '已签到', CANCELLED: '已取消', ROOM_REVIEW: '待初审', SYSTEM_REVIEW: '待终审',
  APPROVED: '已批准', REJECTED: '已驳回', WITHDRAWN: '已撤回', EXPIRED: '审批已超时',
  REVOKED: '已撤销', REPORTED: '待派单', ASSIGNED: '待维修', REPAIRING: '维修中',
  AWAITING_ACCEPTANCE: '待验收', ACCEPTED: '已验收', REWORK_REQUIRED: '待重新派单',
  M2_APPROVAL: '整室申请获批', M3_REPAIR: '报修限制', NO_SHOW: '超时未签到',
  REPORT: '提交报修', ASSIGN: '派单', START: '开始维修', PROGRESS: '维修进度',
  COMPLETE: '提交完工', EVALUATE: '评价', ESCALATE: '超时升级', CANCEL: '撤单',
  OPENING_CHANGE: '开放时间调整', ROOM_CLOSURE: '教室停用',
  SEAT_RETIREMENT: '座位注销', SEAT_SUSPENSION: '座位停用',
  ROOM_APPROVAL: '整室申请获批', REPAIR: '报修限制',
  CREATE_ROOM: '登记教室', UPDATE_ROOM: '修改教室', CREATE_SEAT: '登记座位', UPDATE_SEAT: '修改座位',
  GRANT_ROOM: '授予教室权限', REVOKE_ROOM: '撤销教室权限', CANCEL_PLAN: '撤销计划',
  CLOSE: '停用教室', RESTORE: '恢复教室', HOURS: '调整开放时间', RETIRE_ROOM: '注销教室',
  SUSPEND_SEAT: '停用座位', RESTORE_SEAT: '恢复座位', RETIRE_SEAT: '注销座位',
  ROOM_REPAIR: '教室报修', APPROVAL_OVERLAP: '与已批准的整室安排重叠',
}

export function label(value: string) {
  return labels[value] ?? value
}

export function actorName(id: string) {
  return accounts.find((account) => account.id === id)?.label ?? (id === 'SYSTEM' ? '系统' : id)
}

export function schoolDate(instant: string) {
  return new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai', dateStyle: 'short' })
    .format(new Date(instant))
}

export function schoolTime(instant: string) {
  return new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Asia/Shanghai',
    dateStyle: 'short',
    timeStyle: 'short',
  }).format(new Date(instant))
}

export function slotInstant(local: string) {
  return local + ':00+08:00'
}

// The review server can run on a plain HTTP origin, where randomUUID is unavailable.
export function operationId() {
  if (crypto.randomUUID) return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6]! & 0x0f) | 0x40
  bytes[8] = (bytes[8]! & 0x3f) | 0x80
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
}

export async function api<T>(path: string, method: 'GET' | 'POST' | 'DELETE' = 'GET', body?: unknown): Promise<T> {
  const options: RequestInit = { method, credentials: 'same-origin' }
  if (method !== 'GET') {
    options.headers = { 'Content-Type': 'application/json', 'X-Demo-Request': '1' }
    if (body !== undefined) options.body = JSON.stringify(body)
  }
  const response = await fetch(`${import.meta.env.BASE_URL}api/demo${path}`, options)
  if (!response.ok) {
    const result = (await response.json().catch(() => null)) as { message?: string } | null
    throw new Error(result?.message ?? (response.status === 404
      ? '请确认已启动 web-demo 后端。' : '请求失败，请重试。'))
  }
  return (response.status === 204 ? undefined : await response.json()) as T
}
