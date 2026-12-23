<script setup lang="ts">
import ManagementView, { type ManagementData } from './ManagementView.vue'
import { computed, onMounted, reactive, ref } from 'vue'
import {
  accounts, actorName, api, label, operationId, schoolDate, schoolTime, slotInstant,
  type Actor, type Application, type AvailableSeat, type Booking, type Catalogue, type Message, type Repair,
} from '@/demo'

type Tab = 'booking' | 'checkin' | 'application' | 'repair' | 'inbox' | 'management'
const tabs: { id: Tab; title: string }[] = [
  { id: 'booking', title: '座位预约' },
  { id: 'checkin', title: '签到与预约记录' },
  { id: 'application', title: '整室申请' },
  { id: 'repair', title: '报修工单' },
  { id: 'management', title: '空间与权限管理' },
  { id: 'inbox', title: '站内消息' },
]
const actor = ref<Actor>()
const management = ref<ManagementData>()
const catalogue = ref<Catalogue>()
const active = ref<Tab>('booking')
const busy = ref(false)
const error = ref('')
const notice = ref('')
const session = reactive({ username: 'student', password: '' })
const slot = reactive({ start: '', end: '', outlet: false })
const roomForm = reactive({ roomId: 'library', start: '', end: '', purpose: '' })
const repairForm = reactive({ roomId: 'library', seatId: '', description: '' })
const repairDetail = reactive<Record<string, string>>({})
const checkCodes = reactive<Record<string, string>>({})
const bookingRows = ref<Booking[]>([])
const seats = ref<AvailableSeat[]>()
const selected = ref<AvailableSeat>()
const previousSeat = ref<Booking>()
const mine = ref(false)
const applications = ref<Application[]>([])
const repairs = ref<Repair[]>([])
const messages = ref<Message[]>([])
const roomOperation = ref<string>()
const repairOperation = ref<string>()
const applicationFocus = ref<string>()
const repairFocus = ref<string>()
const bookingFocus = ref<string>()
const composingApplication = ref(false)
const composingRepair = ref(false)
const pageName = computed(() => tabs.find((tab) => tab.id === active.value)?.title)
const seatGroups = computed(() => catalogue.value?.rooms.flatMap((room) => {
  const options = seats.value?.filter((seat) => seat.roomId === room.id) ?? []
  return options.length > 0 ? [{ room, options }] : []
}) ?? [])
const focusedBooking = computed(() =>
  bookingRows.value.find((row) => row.id === bookingFocus.value) ?? bookingRows.value[0])
const focusedApplication = computed(() =>
  applications.value.find((row) => row.id === applicationFocus.value) ?? applications.value[0])
const focusedRepair = computed(() => repairs.value.find((row) => row.id === repairFocus.value) ?? repairs.value[0])
const workspaceName = computed(() => actor.value ? label(actor.value.role) + '工作台' : '')

const canApply = computed(() => actor.value?.kind === 'STUDENT' || actor.value?.kind === 'STAFF')
const canReview = computed(() => actor.value?.role === 'ROOM_ADMIN' || actor.value?.role === 'SYSTEM_ADMIN')
const reviewing = computed(() => canReview.value && !mine.value)
const canReport = computed(() => ['STUDENT', 'ROOM_ADMIN', 'SYSTEM_ADMIN'].includes(actor.value?.role ?? ''))
const visibleTabs = computed(() => tabs.filter((tab) => {
  if (tab.id === 'management') return canReview.value
  if (tab.id === 'booking' || tab.id === 'checkin') return actor.value?.role === 'STUDENT'
  if (tab.id === 'application') return canApply.value || canReview.value
  return true
}))
const repairSeats = computed(() => catalogue.value?.rooms.find((room) => room.id === repairForm.roomId)?.seats.filter(seat => seat.active) ?? [])

function roomName(id: string) {
  return catalogue.value?.rooms.find((room) => room.id === id)?.name ?? id
}

function seatLabel(roomId: string, seatId?: string) {
  if (!seatId) return '整间教室'
  return catalogue.value?.rooms.find(room => room.id === roomId)?.seats.find(s => s.id === seatId)?.label ?? seatId
}

function rebook(row: Booking) {
  previousSeat.value = row
  invalidateSeats()
  slot.start = ''
  slot.end = ''
  slot.outlet = false
  active.value = 'booking'
  error.value = ''
  notice.value = ''
}

async function switchApplications() {
  await run(async () => {
    mine.value = !mine.value
    composingApplication.value = false
    applications.value = []
    applicationFocus.value = undefined
    await reload()
  })
}

function span(start: string, end: string) {
  return schoolTime(start).slice(11) + '–' + schoolTime(end).slice(11)
}

function bookingStatus(row: Booking) {
  return row.status === 'ACTIVE' && row.checkedInAt ? 'CHECKED_IN' : row.status
}

function stateTone(state: string) {
  if (['CHECKED_IN', 'APPROVED', 'ACCEPTED'].includes(state)) return 'positive'
  if (['CANCELLED', 'REJECTED', 'REWORK_REQUIRED', 'EXPIRED', 'REVOKED', 'WITHDRAWN'].includes(state)) return 'negative'
  if (['ROOM_REVIEW', 'SYSTEM_REVIEW', 'AWAITING_ACCEPTANCE', 'REPORTED'].includes(state)) return 'pending'
  return 'neutral'
}

async function run(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await work()
  } catch (failure) {
    error.value = failure instanceof Error ? failure.message : '操作失败，请重试。'
  } finally {
    busy.value = false
  }
}

async function loadCatalogue() {
  const data = await api<Catalogue>('/catalog')
  catalogue.value = data
  if (!slot.start) {
    const date = schoolDate(data.now)
    slot.start = date + 'T10:00'
    slot.end = date + 'T11:00'
    roomForm.start = date + 'T11:00'
    roomForm.end = date + 'T12:00'
  }
}

function clearDrafts() {
  slot.start = ''
  slot.end = ''
  slot.outlet = false
  roomForm.purpose = ''
  repairForm.description = ''
  repairForm.seatId = ''
}

async function reload() {
  switch (active.value) {
    case 'booking':
    case 'checkin': bookingRows.value = await api<Booking[]>('/bookings'); break
    case 'application': applications.value = await api<Application[]>(reviewing.value ? '/applications' : '/applications?mine=true'); break
    case 'repair': repairs.value = await api<Repair[]>('/repairs'); break
    case 'management':
      management.value = undefined
      management.value = await api<ManagementData>('/management')
      break
    case 'inbox': messages.value = await api<Message[]>('/inbox'); break
  }
}

async function saveManagement(command: object) {
  await run(async () => {
    management.value = await api<ManagementData>('/management', 'POST', command)
    notice.value = '管理变更已保存。'
    await loadCatalogue()
    invalidateSeats()
  })
}

async function login() {
  await run(async () => {
    actor.value = await api<Actor>('/session', 'POST', session)
    session.password = ''
    active.value = visibleTabs.value[0]!.id
    await loadCatalogue()
    await reload()
  })
}

async function logout() {
  await run(async () => {
    await api('/session', 'DELETE')
    actor.value = undefined
    clearDrafts()
    previousSeat.value = undefined
    mine.value = false
    seats.value = undefined
    selected.value = undefined
    bookingRows.value = []
    applications.value = []
    repairs.value = []
    messages.value = []
    management.value = undefined
    roomOperation.value = undefined
    repairOperation.value = undefined
    applicationFocus.value = undefined
    repairFocus.value = undefined
    bookingFocus.value = undefined
    composingApplication.value = false
    composingRepair.value = false
    Object.keys(checkCodes).forEach((key) => delete checkCodes[key])
    Object.keys(repairDetail).forEach((key) => delete repairDetail[key])
  })
}

async function selectTab(tab: Tab) {
  await run(async () => {
    active.value = tab
    await reload()
  })
}

async function refresh() {
  await run(async () => {
    await loadCatalogue()
    invalidateSeats()
    await reload()
  })
}

async function advance(minutes: number) {
  await run(async () => {
    await api('/clock', 'POST', { minutes })
    await loadCatalogue()
    invalidateSeats()
    await reload()
    notice.value = '演示时间已推进，当前记录已更新。'
  })
}

function invalidateSeats() {
  seats.value = undefined
  selected.value = undefined
}

async function search() {
  await run(async () => {
    invalidateSeats()
    const parameters = new URLSearchParams({
      start: slotInstant(slot.start), end: slotInstant(slot.end), outlet: String(slot.outlet),
    })
    await loadCatalogue()
    seats.value = await api<AvailableSeat[]>('/seats?' + parameters)
    const prior = previousSeat.value
    if (prior) {
      selected.value = seats.value.find(seat => seat.roomId === prior.roomId && seat.seatId === prior.seatId)
      if (!selected.value) error.value = '原座位不符合当前条件，请更换时段或另选座位。'
    }
  })
}

async function book() {
  await run(async () => {
    if (!selected.value) return
    const booking = await api<{ id: string }>('/bookings', 'POST', {
      roomId: selected.value.roomId,
      seatId: selected.value.seatId,
      start: slotInstant(slot.start),
      end: slotInstant(slot.end),
    })
    previousSeat.value = undefined
    bookingFocus.value = booking.id
    invalidateSeats()
    await reload()
    notice.value = '预约成功，可在「签到与预约记录」查看。'
  })
}

async function checkIn(id: string) {
  await run(async () => {
    await api('/bookings/' + id + '/check-in', 'POST', { code: checkCodes[id] })
    delete checkCodes[id]
    await reload()
    notice.value = '签到成功。'
  })
}

async function submitApplication() {
  await run(async () => {
    roomOperation.value ??= operationId()
    const application = await api<Application>('/applications', 'POST', {
      ...roomForm, operationId: roomOperation.value,
      start: slotInstant(roomForm.start), end: slotInstant(roomForm.end),
    })
    roomOperation.value = undefined
    roomForm.purpose = ''
    mine.value = true
    applicationFocus.value = application.id
    composingApplication.value = false
    await reload()
    notice.value = '申请已提交，等待教室管理员初审。'
  })
}

async function review(row: Application, approve: boolean) {
  await run(async () => {
    const result = await api<Application>('/applications/' + row.id + '/review', 'POST',
      { stage: row.state, approve })
    await reload()
    notice.value = '审批结果 · ' + label(result.state)
  })
}

async function withdraw(row: Application) {
  await run(async () => {
    const result = await api<Application>('/applications/' + row.id + '/withdraw', 'POST')
    await reload()
    notice.value = '申请状态 · ' + label(result.state)
  })
}

async function report() {
  await run(async () => {
    repairOperation.value ??= operationId()
    const order = await api<Repair>('/repairs', 'POST', { ...repairForm, operationId: repairOperation.value })
    repairOperation.value = undefined
    repairForm.description = ''
    repairFocus.value = order.id
    composingRepair.value = false
    await reload()
    notice.value = '报修已提交。'
  })
}

async function repairAction(row: Repair, action: string, passed?: boolean) {
  await run(async () => {
    const result = await api<Repair>('/repairs/' + row.id + '/' + action, 'POST', {
      technician: action === 'assign' ? 'technician' : undefined, detail: repairDetail[row.id], passed,
    })
    delete repairDetail[row.id]
    await reload()
    notice.value = '工单状态 · ' + label(result.state)
  })
}

onMounted(async () => {
  try {
    actor.value = await api<Actor>('/session')
    active.value = visibleTabs.value[0]!.id
  } catch {
    return
  }
  await refresh()
})
</script>

<template>
  <main v-if="!actor" class="sign-in-page">
    <section class="sign-in-cover">
      <div class="portal-brand">
        <span class="portal-mark" aria-hidden="true"><i></i><i></i><i></i></span>
        <span>校园空间服务</span>
      </div>
      <div class="sign-in-intro">
        <div class="cover-rule"></div>
        <h1>自习室预约系统</h1>
        <p>查找学习座位、预约整间教室，或跟进报修处理。</p>
      </div>
      <p class="cover-footer">教学验收环境-test</p>
    </section>
    <section class="sign-in-side">
      <form class="sign-in-form" @submit.prevent="login">
        <div>
          <h2>登录工作台</h2>
          <p class="muted">选择本次验收使用的账号。</p>
        </div>
        <label class="field">演示账号
          <select v-model="session.username">
            <option v-for="account in accounts" :key="account.id" :value="account.id">{{ account.label }}</option>
          </select>
        </label>
        <label class="field">密码
          <input v-model="session.password" type="password" required autocomplete="current-password" />
        </label>
        <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
        <button class="button primary sign-in-button" :disabled="busy">登录 <span aria-hidden="true">→</span></button>
        <p class="sign-in-help">演示密码 <code>demo</code>。切换角色时，先退出再选择对应账号。</p>
      </form>
    </section>
  </main>

  <div v-else class="portal">
    <aside class="sidebar">
      <div class="portal-brand">
        <span class="portal-mark" aria-hidden="true"><i></i><i></i><i></i></span>
        <h1>自习室预约系统</h1>
      </div>
      <div class="sidebar-nav">
        <p>{{ workspaceName }}</p>
        <nav aria-label="业务功能">
          <button v-for="tab in visibleTabs" :key="tab.id" type="button"
            :aria-current="active === tab.id ? 'page' : undefined" :disabled="busy"
            @click="selectTab(tab.id)">
            <span>{{ tab.title }}</span><span class="nav-arrow" aria-hidden="true">›</span>
          </button>
        </nav>
      </div>
      <div class="sidebar-account">
        <span class="avatar" aria-hidden="true">{{ actor.name.slice(0, 1) }}</span>
        <div><strong>{{ actor.name }}</strong><small>{{ label(actor.role) }}</small></div>
        <button class="sign-out" type="button" :disabled="busy" @click="logout">退出</button>
      </div>
    </aside>

    <main class="workspace" :aria-busy="busy">
      <header class="workspace-bar">
        <span class="workspace-context">校园空间服务 <span aria-hidden="true">/</span> {{ workspaceName }}</span>
        <details v-if="catalogue" class="demo-tools">
          <summary><span>{{ schoolTime(catalogue.now) }}</span><span>验收工具</span></summary>
          <div class="demo-popover">
            <strong>学校演示时间</strong>
            <p>{{ schoolTime(catalogue.now) }} · UTC+8</p>
            <p class="muted">推进时间可验证签到窗口和未签到处置。</p>
            <div class="action-row">
              <button class="button" :disabled="busy" @click="advance(5)">+5 分钟</button>
              <button class="button" :disabled="busy" @click="advance(21)">+21 分钟</button>
              <button class="button" :disabled="busy" @click="advance(60)">+1 小时</button>
            </div>
          </div>
        </details>
      </header>

      <div class="workspace-content">
        <div class="page-heading">
          <h2>{{ pageName }}</h2>
          <div class="action-row">
            <button class="button plain" :disabled="busy" @click="refresh">刷新记录</button>
            <button v-if="active === 'application' && canReview" class="button"
              :disabled="busy" @click="switchApplications">{{ reviewing ? '我的申请' : '待我审批' }}</button>
            <button v-if="active === 'application' && canApply" class="button primary"
              :disabled="busy" @click="composingApplication = true">新建申请</button>
            <button v-if="active === 'repair' && canReport" class="button primary"
              :disabled="busy" @click="composingRepair = true">新建报修</button>
          </div>
        </div>
        <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
        <p v-if="notice" class="feedback success" role="status">{{ notice }}</p>

        <template v-if="active === 'booking'">
          <section class="surface">
            <div class="section-heading"><h3>查询时段</h3><span>学校时间 · 整点预约</span></div>
            <div v-if="previousSeat" class="filter-line">
              <strong>再订 {{ roomName(previousSeat.roomId) }} · {{ seatLabel(previousSeat.roomId, previousSeat.seatId) }}</strong>
              <span class="muted">请选择新时段，查询后会重新核对原座位。</span>
              <button class="button plain small" :disabled="busy" @click="previousSeat = undefined; invalidateSeats()">取消再订</button>
            </div>
            <form class="filter-line" @submit.prevent="search" @change="invalidateSeats">
              <label class="field">开始时间 <input v-model="slot.start" type="datetime-local" step="3600" required /></label>
              <label class="field">结束时间 <input v-model="slot.end" type="datetime-local" step="3600" required /></label>
              <label class="checkbox"><input v-model="slot.outlet" type="checkbox" /> 只看带插座座位</label>
              <button class="button primary" :disabled="busy">查询座位</button>
            </form>
          </section>
          <div class="workspace-grid">
            <section class="surface">
              <div class="section-heading"><h3>可预约座位</h3><span v-if="seats">{{ seats.length }} 个座位</span></div>
              <p v-if="!seats" class="empty">选择一个时段并查询可预约座位。</p>
              <p v-else-if="seats.length === 0" class="empty">该时段没有符合条件的座位。</p>
              <div v-else class="room-groups">
                <section v-for="group in seatGroups" :key="group.room.id" class="room-group">
                  <header><h4>{{ group.room.name }}</h4><span>{{ group.room.department ?? '全校开放' }}</span></header>
                  <div class="seat-grid">
                    <button v-for="seat in group.options" :key="seat.seatId" class="seat-option" type="button"
                      :aria-label="group.room.name + ' ' + seatLabel(seat.roomId, seat.seatId) + (seat.powerOutlet ? ' 有插座' : ' 无插座')"
                      :aria-pressed="selected?.roomId === seat.roomId && selected?.seatId === seat.seatId"
                      :disabled="busy" @click="selected = seat">
                      <strong>{{ seatLabel(seat.roomId, seat.seatId) }}</strong><small>{{ seat.powerOutlet ? '有插座' : '无插座' }}</small>
                    </button>
                  </div>
                </section>
              </div>
            </section>
            <aside class="surface detail-panel">
              <div class="section-heading"><h3>预约确认</h3></div>
              <p v-if="!selected" class="empty">选择座位后，可在这里核对并提交。</p>
              <template v-else>
                <div class="detail-content">
                  <div class="detail-title"><h4>{{ roomName(selected.roomId) }}</h4><span>{{ seatLabel(selected.roomId, selected.seatId) }}</span></div>
                  <dl class="facts">
                    <div><dt>使用日期</dt><dd>{{ slot.start.slice(0, 10) }}</dd></div>
                    <div><dt>使用时段</dt><dd>{{ slot.start.slice(11) }}–{{ slot.end.slice(11) }}</dd></div>
                  </dl>
                </div>
                <div class="detail-footer"><button class="button primary" :disabled="busy" @click="book">提交预约</button></div>
              </template>
            </aside>
          </div>
        </template>

        <div v-else-if="active === 'checkin'" class="workspace-grid">
          <section class="surface records">
            <div class="section-heading"><h3>我的预约</h3><span>{{ bookingRows.length }} 条记录</span></div>
            <p v-if="!bookingRows.length" class="empty">暂无预约记录。</p>
            <div v-else class="table-scroll">
              <table>
                <thead><tr><th scope="col">教室与座位</th><th scope="col">使用时间</th><th scope="col">状态</th></tr></thead>
                <tbody>
                  <tr v-for="row in bookingRows" :key="row.id" :class="{ 'selected-row': focusedBooking?.id === row.id }">
                    <td>
                      <button class="record-link" :aria-pressed="focusedBooking?.id === row.id"
                        :disabled="busy" @click="bookingFocus = row.id">{{ roomName(row.roomId) }} · {{ seatLabel(row.roomId, row.seatId) }}</button>
                    </td>
                    <td><strong>{{ schoolDate(row.start) }}</strong><small>{{ span(row.start, row.end) }}</small></td>
                    <td><span class="status" :data-tone="stateTone(bookingStatus(row))">{{ label(bookingStatus(row)) }}</span></td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
          <aside class="surface detail-panel">
            <div class="section-heading"><h3>预约详情</h3></div>
            <p v-if="!focusedBooking" class="empty">新预约会显示在这里。</p>
            <template v-else>
              <div class="detail-content">
                <div class="detail-title"><h4>{{ roomName(focusedBooking.roomId) }}</h4><span>{{ seatLabel(focusedBooking.roomId, focusedBooking.seatId) }}</span></div>
                <dl class="facts">
                  <div><dt>使用时间</dt><dd>{{ schoolDate(focusedBooking.start) }} {{ span(focusedBooking.start, focusedBooking.end) }}</dd></div>
                  <div v-if="focusedBooking.checkedInAt"><dt>签到时间</dt><dd>{{ schoolTime(focusedBooking.checkedInAt) }}</dd></div>
                  <div v-if="focusedBooking.cancelReason"><dt>取消原因</dt><dd>{{ label(focusedBooking.cancelReason) }}</dd></div>
                  <div v-if="focusedBooking.violationAt"><dt>违约记录</dt><dd>{{ schoolTime(focusedBooking.violationAt) }}</dd></div>
                </dl>
              </div>
              <div class="detail-footer">
                <button class="button" :disabled="busy" @click="rebook(focusedBooking)">用此座位重新预约</button>
              </div>
              <form v-if="focusedBooking.status === 'ACTIVE' && !focusedBooking.checkedInAt"
                class="detail-footer form-body" @submit.prevent="checkIn(focusedBooking.id)">
                <label class="field">教室使用日编码 <input v-model="checkCodes[focusedBooking.id]" required autocomplete="off" /></label>
                <small class="muted">请查看教室现场屏幕，输入 {{ schoolDate(focusedBooking.start) }} 的编码。</small>
                <button class="button primary" :disabled="busy">确认签到</button>
              </form>
            </template>
          </aside>
        </div>

        <div v-else-if="active === 'application'" class="workspace-grid">
          <section class="surface records">
            <div class="section-heading"><h3>{{ reviewing ? '待我审批' : '我的整室申请' }}</h3><span>{{ applications.length }} 条记录</span></div>
            <p v-if="!applications.length" class="empty">{{ reviewing ? '当前没有待审批的申请。' : '当前没有整室申请。' }}</p>
            <div v-else class="table-scroll">
              <table>
                <thead><tr><th scope="col">申请教室</th><th scope="col">使用时间</th><th scope="col">状态</th></tr></thead>
                <tbody>
                  <tr v-for="row in applications" :key="row.id" :class="{ 'selected-row': focusedApplication?.id === row.id && !composingApplication }">
                    <td>
                      <button class="record-link" :aria-pressed="focusedApplication?.id === row.id && !composingApplication"
                        :disabled="busy" @click="applicationFocus = row.id; composingApplication = false">{{ roomName(row.slot.roomId) }}</button>
                      <small>{{ reviewing ? actorName(row.applicant) : row.purpose }}</small>
                    </td>
                    <td><strong>{{ schoolDate(row.slot.start) }}</strong><small>{{ span(row.slot.start, row.slot.end) }}</small></td>
                    <td><span class="status" :data-tone="stateTone(row.state)">{{ label(row.state) }}</span></td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
          <aside class="surface detail-panel">
            <template v-if="composingApplication">
              <div class="section-heading"><h3>新建整室申请</h3><button class="button plain small" @click="composingApplication = false" :disabled="busy">关闭</button></div>
              <form class="detail-content form-body" @submit.prevent="submitApplication" @change="roomOperation = undefined">
                <label class="field">教室
                  <select v-model="roomForm.roomId">
                    <option v-for="room in catalogue?.rooms" :key="room.id" :value="room.id">{{ room.name }}</option>
                  </select>
                </label>
                <label class="field">开始时间 <input v-model="roomForm.start" type="datetime-local" step="3600" required /></label>
                <label class="field">结束时间 <input v-model="roomForm.end" type="datetime-local" step="3600" required /></label>
                <label class="field">申请用途 <textarea v-model="roomForm.purpose" required rows="3" /></label>
                <button class="button primary" :disabled="busy">提交整室申请</button>
              </form>
            </template>
            <template v-else>
              <div class="section-heading"><h3>申请详情</h3></div>
              <p v-if="!focusedApplication" class="empty">选择一条申请查看详情。</p>
              <template v-else>
                <div class="detail-content">
                  <div class="detail-title"><h4>{{ roomName(focusedApplication.slot.roomId) }}</h4>
                    <span class="status" :data-tone="stateTone(focusedApplication.state)">{{ label(focusedApplication.state) }}</span></div>
                  <dl class="facts">
                    <div><dt>申请人</dt><dd>{{ actorName(focusedApplication.applicant) }}</dd></div>
                    <div><dt>使用时间</dt><dd>{{ schoolDate(focusedApplication.slot.start) }} {{ span(focusedApplication.slot.start, focusedApplication.slot.end) }}</dd></div>
                    <div><dt>申请用途</dt><dd>{{ focusedApplication.purpose }}</dd></div>
                    <div v-if="focusedApplication.reason && !focusedApplication.reason.startsWith('REVIEW_')">
                      <dt>处理原因</dt><dd>{{ label(focusedApplication.reason) }}</dd></div>
                    <div v-if="focusedApplication.unavailableSeats.length"><dt>不可用座位</dt><dd>{{ focusedApplication.unavailableSeats.map(id => seatLabel(focusedApplication!.slot.roomId, id)).join('、') }}</dd></div>
                  </dl>
                </div>
                <div v-if="reviewing" class="detail-footer action-row">
                  <button class="button primary" :disabled="busy" @click="review(focusedApplication, true)">
                    {{ focusedApplication.state === 'ROOM_REVIEW' ? '初审通过' : '终审通过' }}</button>
                  <button class="button danger" :disabled="busy" @click="review(focusedApplication, false)">驳回申请</button>
                </div>
                <div v-else-if="['ROOM_REVIEW', 'SYSTEM_REVIEW'].includes(focusedApplication.state)" class="detail-footer">
                  <button class="button danger" :disabled="busy" @click="withdraw(focusedApplication)">撤回申请</button>
                </div>
              </template>
            </template>
          </aside>
        </div>

        <div v-else-if="active === 'repair'" class="workspace-grid">
          <section class="surface records">
            <div class="section-heading"><h3>工单列表</h3><span>{{ repairs.length }} 条记录</span></div>
            <p v-if="!repairs.length" class="empty">当前没有可查看的工单。</p>
            <div v-else class="table-scroll">
              <table>
                <thead><tr><th scope="col">报修地点</th><th scope="col">维修人员</th><th scope="col">状态</th></tr></thead>
                <tbody>
                  <tr v-for="row in repairs" :key="row.id" :class="{ 'selected-row': focusedRepair?.id === row.id && !composingRepair }">
                    <td><button class="record-link" :aria-pressed="focusedRepair?.id === row.id && !composingRepair"
                      :disabled="busy" @click="repairFocus = row.id; composingRepair = false">
                      {{ roomName(row.resource.roomId) }} · {{ seatLabel(row.resource.roomId, row.resource.seatId) }}</button>
                      <small>{{ row.description }}</small></td>
                    <td>{{ row.technician ? actorName(row.technician) : '未派单' }}</td>
                    <td><span class="status" :data-tone="stateTone(row.state)">{{ label(row.state) }}</span>
                      <small v-if="row.escalated">已升级</small></td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
          <aside class="surface detail-panel">
            <template v-if="composingRepair">
              <div class="section-heading"><h3>新建报修</h3><button class="button plain small" @click="composingRepair = false" :disabled="busy">关闭</button></div>
              <form class="detail-content form-body" @submit.prevent="report" @change="repairOperation = undefined">
                <label class="field">教室
                  <select v-model="repairForm.roomId" @change="repairForm.seatId = ''">
                    <option v-for="room in catalogue?.rooms" :key="room.id" :value="room.id">{{ room.name }}</option>
                  </select>
                </label>
                <label class="field">报修范围
                  <select v-model="repairForm.seatId">
                    <option value="">整间教室</option>
                    <option v-for="seat in repairSeats" :key="seat.id" :value="seat.id">座位 {{ seat.label }}</option>
                  </select>
                </label>
                <label class="field">故障描述 <textarea v-model="repairForm.description" required rows="3" /></label>
                <button class="button primary" :disabled="busy">提交报修</button>
              </form>
            </template>
            <template v-else>
              <div class="section-heading"><h3>工单详情</h3></div>
              <p v-if="!focusedRepair" class="empty">选择一张工单查看进度和可执行的操作。</p>
              <template v-else>
                <div class="detail-content">
                  <div class="detail-title"><h4>{{ roomName(focusedRepair.resource.roomId) }}</h4>
                    <span>{{ seatLabel(focusedRepair.resource.roomId, focusedRepair.resource.seatId) }}</span></div>
                  <dl class="facts">
                    <div><dt>报修人</dt><dd>{{ actorName(focusedRepair.reporter) }}</dd></div>
                    <div><dt>故障描述</dt><dd>{{ focusedRepair.description }}</dd></div>
                  </dl>
                  <details v-if="focusedRepair.history.length" class="record-events">
                    <summary>处理记录（{{ focusedRepair.history.length }}）</summary>
                    <ol>
                      <li v-for="(event, index) in focusedRepair.history" :key="index">
                        <strong>{{ label(event.action) }}</strong>
                        <small>{{ schoolTime(event.at) }} · {{ actorName(event.actor) }}</small>
                        <p v-if="event.detail">{{ event.detail }}</p>
                      </li>
                    </ol>
                  </details>
                </div>
                <div v-if="(actor.roles.includes('ROOM_ADMIN') && ['REPORTED', 'REWORK_REQUIRED', 'AWAITING_ACCEPTANCE'].includes(focusedRepair.state)) ||
                  (actor.id === focusedRepair.technician && ['ASSIGNED', 'REPAIRING'].includes(focusedRepair.state)) ||
                  (actor.id === focusedRepair.reporter && (focusedRepair.state === 'ACCEPTED' ||
                    (focusedRepair.round === 0 && ['REPORTED', 'ASSIGNED'].includes(focusedRepair.state))))"
                  class="detail-footer form-body">
                  <label v-if="['REPAIRING', 'AWAITING_ACCEPTANCE', 'ACCEPTED'].includes(focusedRepair.state)" class="field">
                    {{ focusedRepair.state === 'ACCEPTED' ? '评价内容' : '处理说明' }}
                    <textarea v-model="repairDetail[focusedRepair.id]" rows="2" />
                  </label>
                  <div class="action-row">
                    <button v-if="actor.roles.includes('ROOM_ADMIN') && ['REPORTED', 'REWORK_REQUIRED'].includes(focusedRepair.state)"
                      class="button primary" :disabled="busy" @click="repairAction(focusedRepair, 'assign')">派给演示维修员</button>
                    <button v-if="actor.id === focusedRepair.technician && focusedRepair.state === 'ASSIGNED'"
                      class="button primary" :disabled="busy" @click="repairAction(focusedRepair, 'start')">开始维修</button>
                    <template v-if="actor.id === focusedRepair.technician && focusedRepair.state === 'REPAIRING'">
                      <button class="button primary" :disabled="busy || !repairDetail[focusedRepair.id]?.trim()" @click="repairAction(focusedRepair, 'complete')">提交完工</button>
                      <button class="button" :disabled="busy || !repairDetail[focusedRepair.id]?.trim()" @click="repairAction(focusedRepair, 'progress')">登记进度</button>
                    </template>
                    <template v-if="actor.roles.includes('ROOM_ADMIN') && focusedRepair.state === 'AWAITING_ACCEPTANCE'">
                      <button class="button primary" :disabled="busy || !repairDetail[focusedRepair.id]?.trim()" @click="repairAction(focusedRepair, 'inspect', true)">验收通过</button>
                      <button class="button danger" :disabled="busy || !repairDetail[focusedRepair.id]?.trim()" @click="repairAction(focusedRepair, 'inspect', false)">退回维修</button>
                    </template>
                    <button v-if="actor.id === focusedRepair.reporter && focusedRepair.state === 'ACCEPTED'"
                      class="button primary" :disabled="busy || !repairDetail[focusedRepair.id]?.trim()" @click="repairAction(focusedRepair, 'evaluate')">提交评价</button>
                    <button v-if="actor.id === focusedRepair.reporter && focusedRepair.round === 0 && ['REPORTED', 'ASSIGNED'].includes(focusedRepair.state)"
                      class="button danger" :disabled="busy" @click="repairAction(focusedRepair, 'cancel')">撤单</button>
                  </div>
                </div>
              </template>
            </template>
          </aside>
        </div>

        <template v-else-if="active === 'management'">
          <ManagementView v-if="management && catalogue" :data="management" :now="catalogue.now"
            :busy="busy" :actor-id="actor.id" @save="saveManagement" />
        </template>

        <section v-else class="surface inbox">
          <div class="section-heading"><h3>收件箱</h3><span>{{ messages.length }} 条消息</span></div>
          <p v-if="!messages.length" class="empty">暂无已投递的消息。</p>
          <article v-for="message in messages" :key="message.id">
            <p>{{ message.text }}</p><time :datetime="message.sentAt">{{ schoolTime(message.sentAt) }}</time>
          </article>
        </section>
      </div>
    </main>
  </div>
</template>

<style src="./workspace.css"></style>
