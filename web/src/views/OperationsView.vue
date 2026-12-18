<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { actorName, api, label, schoolDate, schoolTime, type Booking } from '@/demo'
import type { ManagementData } from './ManagementView.vue'

const props = defineProps<{ room: ManagementData['rooms'][number]; now: string; data: ManagementData }>()
type Code = { useDate: string; value: string }
type Entry = { id: string; actorId: string; action: string; seatId: string | null; createdAt: string; effectiveAt: string | null }
type Report = {
  total: number; cancelled: number; checkedIn: number; violations: number; checkInRate: number | null
  rows: { booking: Booking; studentName: string; seatCode: string }[]
}
const mode = ref<'bookings' | 'history' | 'codes'>()
const date = ref(schoolDate(props.now))
const page = ref(0)
const report = ref<Report>()
const entries = ref<Entry[]>([])
const codes = ref<Code[]>([])
const error = ref('')
const loading = ref(false)
const screen = ref<HTMLDialogElement>()
const next = computed(() => report.value ? (page.value + 1) * 50 < report.value.total : entries.value.length === 50)
let timer: number | undefined
let version = 0

function stop() {
  version++
  window.clearTimeout(timer)
}

async function load(index = 0) {
  stop()
  const current = version
  const view = mode.value
  if (!view) return
  page.value = index
  error.value = ''
  loading.value = true
  report.value = undefined
  entries.value = []
  try {
    const params = new URLSearchParams({ room: props.room.roomId, date: date.value, page: String(index) })
    const url = '/management/' + view + '?' + params
    if (view === 'codes') {
      const result = await api<Code[]>(url)
      if (current !== version) return
      codes.value = result
      if (!result.length) error.value = '该教室已注销，无需展示签到码。'
      timer = window.setTimeout(() => load(), 15000)
    } else if (view === 'bookings') {
      const result = await api<Report>(url)
      if (current === version) report.value = result
    } else {
      const result = await api<Entry[]>(url)
      if (current === version) entries.value = result
    }
  } catch (failure) {
    if (current !== version) return
    codes.value = []
    error.value = failure instanceof Error ? failure.message : '暂时无法加载记录'
  } finally {
    if (current === version) loading.value = false
  }
}

function open(view: typeof mode.value) {
  mode.value = view
  if (view === 'codes') screen.value?.showModal()
  void load()
}

function close() {
  stop()
  mode.value = undefined
  codes.value = []
  entries.value = []
  report.value = undefined
  error.value = ''
  loading.value = false
}

function seatCode(id: string) {
  return props.data.seats.find(s => s.roomId === props.room.roomId && s.seatId === id)?.code ?? id
}

watch(() => props.data, () => { if (mode.value) void load() })
onBeforeUnmount(stop)
</script>

<template>
  <section class="surface">
    <div class="section-heading"><h3>教室运营</h3><span>{{ room.name }}</span></div>
    <div class="filter-line">
      <button type="button" class="button" :aria-pressed="mode === 'bookings'" @click="open('bookings')">预约与签到统计</button>
      <button type="button" class="button" :aria-pressed="mode === 'history'" @click="open('history')">管理记录</button>
      <button type="button" class="button primary" @click="open('codes')">展示教室签到码</button>
      <button v-if="mode" type="button" class="button plain" @click="close">收起</button>
    </div>
    <dialog ref="screen" aria-label="教室签到码" @close="close">
      <h2>{{ room.name }} · 现场签到</h2>
      <p>请按预约使用日期输入对应编码</p>
      <div v-for="code in codes" :key="code.useDate">
        <time>{{ code.useDate }}</time>
        <strong>{{ code.value }}</strong>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
      <button type="button" class="button" @click="screen?.close()">退出展示</button>
    </dialog>
    <template v-if="mode === 'bookings' || mode === 'history'">
      <form v-if="mode === 'bookings'" class="filter-line" @submit.prevent="load()">
        <label class="field">预约使用日
          <input v-model="date" type="date" required @input="stop(); report = undefined; loading = false; page = 0" />
        </label>
        <button class="button primary" :disabled="loading">查询</button>
      </form>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <p v-else-if="loading" class="empty" role="status">正在查询…</p>
      <template v-else-if="report">
        <dl class="metrics">
          <div><dt>预约总量</dt><dd>{{ report.total }}</dd></div>
          <div><dt>取消数</dt><dd>{{ report.cancelled }}</dd></div>
          <div><dt>签到量</dt><dd>{{ report.checkedIn }}</dd></div>
          <div><dt>未签到违约</dt><dd>{{ report.violations }}</dd></div>
          <div><dt>签到率</dt><dd>{{ report.checkInRate === null ? '—' : (report.checkInRate * 100).toFixed(1) + '%' }}</dd></div>
        </dl>
        <p class="hint">预约总量含取消记录。签到率只计已签到和超时未签到的预约，暂无确定结果时显示横线。</p>
        <div v-if="report.rows.length" class="table-scroll">
          <table>
            <thead><tr><th>学生</th><th>座位</th><th>时段</th><th>签到时间</th><th>取消原因</th><th>违约时间</th></tr></thead>
            <tbody>
              <tr v-for="{ booking: row, studentName, seatCode: code } in report.rows" :key="row.id">
                <td>{{ studentName }}</td><td>{{ code }}</td>
                <td>{{ schoolTime(row.start).slice(11) }}–{{ schoolTime(row.end).slice(11) }}</td>
                <td>{{ row.checkedInAt ? schoolTime(row.checkedInAt) : '—' }}</td>
                <td>{{ row.cancelReason ? label(row.cancelReason) : '—' }}</td>
                <td>{{ row.violationAt ? schoolTime(row.violationAt) : '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="empty">该日暂无预约。</p>
      </template>
      <template v-else-if="mode === 'history'">
        <div v-if="entries.length" class="table-scroll">
          <table>
            <thead><tr><th>操作时间</th><th>操作人</th><th>变更</th><th>座位</th><th>计划生效时间</th></tr></thead>
            <tbody>
              <tr v-for="entry in entries" :key="entry.id">
                <td>{{ schoolTime(entry.createdAt) }}</td><td>{{ actorName(entry.actorId) }}</td>
                <td>{{ label(entry.action) }}</td><td>{{ entry.seatId ? seatCode(entry.seatId) : '—' }}</td>
                <td>{{ entry.effectiveAt ? schoolTime(entry.effectiveAt) : '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="empty">暂无更多管理记录。</p>
      </template>
      <div v-if="!loading && (page || next)" class="filter-line">
        <button type="button" class="button" :disabled="!page" @click="load(page - 1)">上一页</button>
        <span>第 {{ page + 1 }} 页</span>
        <button type="button" class="button" :disabled="!next" @click="load(page + 1)">下一页</button>
      </div>
    </template>
  </section>
</template>

<style scoped>
button[aria-pressed="true"] { border-color: var(--primary); background: var(--selected); color: var(--primary); }
.metrics { margin: 0; display: grid; grid-template-columns: repeat(auto-fit, minmax(100px, 1fr)); gap: 16px; padding: 18px; background: var(--selected); }
.metrics dt, .hint { font-size: 13px; color: var(--muted); }
.metrics dd { margin: 4px 0 0; font-size: 24px; font-weight: 650; font-variant-numeric: tabular-nums; }
.hint { padding: 12px 18px; }
dialog { width: 100vw; max-width: none; height: 100dvh; max-height: none; border: 0; text-align: center; color: white; background: var(--sidebar); }
dialog[open] { display: grid; align-content: center; justify-items: center; gap: 3vh; }
dialog strong { display: block; font-size: min(14vw, 17vh); font-variant-numeric: tabular-nums; letter-spacing: .05em; }
dialog time { color: #93e5d2; font-size: min(5vw, 4vh); }
</style>
