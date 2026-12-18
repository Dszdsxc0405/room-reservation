<script lang="ts">
type ManagedRoom = {
  roomId: string
  code: string
  name: string
  department: string | null
  active: boolean
  opensAt: string
  closesAt: string
}
type ManagedSeat = {
  roomId: string
  seatId: string
  code: string
  powerOutlet: boolean
  active: boolean
}
export type ManagementData = {
  rooms: ManagedRoom[]
  seats: ManagedSeat[]
  policy: { personalMaxHours: number; roomMaxHours: number; zone: string }
  staff: { userId: string; displayName: string; roles: string[] }[]
  grants: { roomId: string; userId: string; role: string }[]
  plans: {
    id: string
    roomId: string
    seatId: string | null
    kind: string
    effectiveAt: string
    opensAt: string | null
    closesAt: string | null
  }[]
  systemAdmin: boolean
  retiredRooms: string[]
  retiredSeats: string[]
}
</script>

<script setup lang="ts">
import OperationsView from './OperationsView.vue'
import { computed, reactive, ref, watch } from 'vue'
import { label, operationId, schoolTime, slotInstant } from '@/demo'

const props = defineProps<{ data: ManagementData; now: string; busy: boolean; actorId: string }>()
const emit = defineEmits<{ save: [command: object] }>()
const roomId = ref(props.data.rooms[0]?.roomId ?? '')
const room = computed(() => props.data.rooms.find(item => item.roomId === roomId.value))
const retired = computed(() => props.data.retiredRooms.includes(roomId.value))
const seats = computed(() => props.data.seats.filter(item => item.roomId === roomId.value))
const plans = computed(() => props.data.plans.filter(item => item.roomId === roomId.value))
const admins = computed(() => props.data.staff.filter(item => item.userId !== props.actorId && item.roles.includes('ROOM_ADMIN')))
const newRoom = reactive({ roomId: '', name: '', code: '', department: '', userId: '', opensAt: '08:00', closesAt: '22:00' })
const editRoom = reactive({ name: '', code: '', department: '' })
const seatId = ref('')
const seat = computed(() => seats.value.find(item => item.seatId === seatId.value))
const editSeat = reactive({ seatId: '', code: '', powerOutlet: false })
const limits = reactive({ personalMaxHours: 0, roomMaxHours: 0 })
const planLabels: Record<string, string> = {
  HOURS: '调整开放时间', CLOSE: '停用教室', RESTORE: '恢复教室', RETIRE_ROOM: '注销教室',
  SUSPEND_SEAT: '停用座位', RESTORE_SEAT: '恢复座位', RETIRE_SEAT: '注销座位',
}
const plan = reactive({ kind: 'HOURS', effectiveAt: '', opensAt: '', closesAt: '', seatId: '' })
const userId = ref(props.data.staff[0]?.userId ?? '')
const role = ref('ROOM_ADMIN')
const person = computed(() => props.data.staff.find(item => item.userId === userId.value))
const hasRole = computed(() => person.value?.roles.includes(role.value))
const hasGrant = computed(() => props.data.grants.some(item =>
  item.userId === userId.value && item.role === role.value && item.roomId === roomId.value))
let pending: { action: string; key: string; operationId: string } | undefined

watch(roomId, () => {
  seatId.value = ''
  plan.effectiveAt = ''
  plan.seatId = ''
  plan.kind = 'HOURS'
})
watch(room, value => {
  if (!value) return
  Object.assign(editRoom, { name: value.name, code: value.code, department: value.department ?? '' })
  plan.opensAt = value.opensAt.slice(0, 5)
  plan.closesAt = value.closesAt.slice(0, 5)
}, { immediate: true })
watch([seat, roomId], () => {
  editSeat.seatId = seat.value?.seatId ?? ''
  editSeat.code = seat.value?.code ?? ''
  editSeat.powerOutlet = seat.value?.powerOutlet ?? false
}, { immediate: true })
watch(() => props.data, data => {
  limits.personalMaxHours = data.policy.personalMaxHours
  limits.roomMaxHours = data.policy.roomMaxHours
  if (pending) {
    if (pending.action === 'CREATE_ROOM') {
      roomId.value = newRoom.roomId
      Object.assign(newRoom, { roomId: '', name: '', code: '', department: '' })
    }
    if (pending.action === 'CREATE_SEAT') {
      seatId.value = editSeat.seatId
    }
    plan.effectiveAt = ''
    pending = undefined
  }
  if (!room.value) roomId.value = data.rooms[0]?.roomId ?? ''
}, { immediate: true })

function submit(action: string, fields: object) {
  if (props.busy) return
  const command = { action, ...fields }
  const key = JSON.stringify(command)
  if (pending?.key !== key) pending = { action, key, operationId: operationId() }
  emit('save', { ...command, operationId: pending.operationId })
}

function savePlan() {
  if (plan.kind.startsWith('RETIRE_') && !window.confirm('注销生效后无法恢复，原有记录将保留。确认注销？')) return
  if (!plan.kind.startsWith('RESTORE') && !window.confirm(
    '保存后会立即取消或撤销受影响的未来安排并通知用户。即使撤销计划，已取消的安排也不会自动恢复。确认保存？',
  )) return
  submit(plan.kind, {
    roomId: roomId.value,
    effectiveAt: plan.effectiveAt ? slotInstant(plan.effectiveAt) : null,
    opensAt: plan.kind === 'HOURS' ? plan.opensAt : undefined,
    closesAt: plan.kind === 'HOURS' ? plan.closesAt : undefined,
    seatId: plan.kind.endsWith('_SEAT') ? plan.seatId : undefined,
  })
}
</script>

<template>
  <fieldset class="management" :disabled="busy" aria-label="空间与权限管理">
    <section class="surface">
      <div class="section-heading">
        <h3>管理范围</h3>
        <span>{{ data.rooms.length }} 间教室</span>
      </div>
      <div v-if="data.rooms.length" class="filter-line">
        <label class="field">当前教室
          <select v-model="roomId">
            <option v-for="item in data.rooms" :key="item.roomId" :value="item.roomId">
              {{ item.name }} · {{ item.code }}
            </option>
          </select>
        </label>
        <p v-if="room" class="muted">
          {{ retired ? '已注销' : room.active ? '正常' : '停用' }} · {{ room.opensAt.slice(0, 5) }}–{{ room.closesAt.slice(0, 5) }}
        </p>
      </div>
      <p v-else class="empty">暂无可管理的教室。</p>
      <details v-if="data.systemAdmin">
        <summary>登记新教室</summary>
        <form class="filter-line" @submit.prevent="submit('CREATE_ROOM', { ...newRoom, department: newRoom.department || null })">
          <label class="field">教室标识<input v-model.trim="newRoom.roomId" required /></label>
          <label class="field">唯一编号<input v-model.trim="newRoom.code" required /></label>
          <label class="field">名称<input v-model.trim="newRoom.name" required /></label>
          <label class="field">院系<input v-model.trim="newRoom.department" placeholder="留空面向全校" /></label>
          <label class="field">开放时间<input v-model="newRoom.opensAt" type="time" required /></label>
          <label class="field">关闭时间<input v-model="newRoom.closesAt" type="time" required /></label>
          <label class="field">首位教室管理员
            <select v-model="newRoom.userId" required>
              <option disabled value="">请选择管理员</option>
              <option v-for="admin in admins" :key="admin.userId" :value="admin.userId">{{ admin.displayName }}</option>
            </select>
          </label>
          <button class="button primary">登记教室</button>
        </form>
      </details>
    </section>

    <OperationsView v-if="room" :key="room.roomId" :room="room" :now="now" :data="data" />
    <template v-if="room && !retired">
      <section class="surface">
        <div class="section-heading"><h3>教室资料</h3><span>{{ room.roomId }}</span></div>
        <form class="filter-line" @submit.prevent="submit('UPDATE_ROOM', { roomId, ...editRoom, department: editRoom.department || null })">
          <label class="field">唯一编号<input v-model.trim="editRoom.code" required /></label>
          <label class="field">名称<input v-model.trim="editRoom.name" required /></label>
          <label class="field">院系<input v-model.trim="editRoom.department" placeholder="留空面向全校" /></label>
          <button class="button primary">保存教室资料</button>
        </form>
      </section>

      <section class="surface">
        <div class="section-heading"><h3>座位管理</h3><span>{{ seats.length }} 个座位</span></div>
        <form class="filter-line" @submit.prevent="submit(seat ? 'UPDATE_SEAT' : 'CREATE_SEAT', { roomId, ...editSeat })">
          <label class="field">选择座位
            <select v-model="seatId">
              <option value="">登记新座位</option>
              <option v-for="item in seats" :key="item.seatId" :value="item.seatId">
                {{ item.code }} · {{ data.retiredSeats.includes(item.code) ? '已注销' : item.active ? '正常' : '停用' }}
              </option>
            </select>
          </label>
          <label v-if="!seat" class="field">座位标识<input v-model.trim="editSeat.seatId" required /></label>
          <label class="field">唯一编号<input v-model.trim="editSeat.code" required :disabled="!!seat && data.retiredSeats.includes(seat.code)" /></label>
          <label class="checkbox"><input v-model="editSeat.powerOutlet" type="checkbox" :disabled="!!seat && data.retiredSeats.includes(seat.code)" />有插座</label>
          <button class="button primary" :disabled="!!seat && data.retiredSeats.includes(seat.code)">{{ seat ? '保存座位' : '登记座位' }}</button>
        </form>
      </section>

      <section class="surface">
        <div class="section-heading"><h3>开放与停用计划</h3><span>学校时间 · 留空立即生效</span></div>
        <form class="filter-line" @submit.prevent="savePlan">
          <label class="field">操作
            <select v-model="plan.kind">
              <option v-for="(name, kind) in planLabels" :key="kind" :value="kind">{{ name }}</option>
            </select>
          </label>
          <template v-if="plan.kind === 'HOURS'">
            <label class="field">开放时间<input v-model="plan.opensAt" type="time" required /></label>
            <label class="field">关闭时间<input v-model="plan.closesAt" type="time" required /></label>
          </template>
          <label v-if="plan.kind.endsWith('_SEAT')" class="field">选择座位
            <select v-model="plan.seatId" required>
              <option disabled value="">请选择座位</option>
              <option v-for="item in seats.filter(item => !data.retiredSeats.includes(item.code))" :key="item.seatId" :value="item.seatId">{{ item.code }}</option>
            </select>
          </label>
          <label class="field">生效时间<input v-model="plan.effectiveAt" type="datetime-local" :min="schoolTime(now).replace(' ', 'T')" /></label>
          <button class="button primary">保存计划</button>
        </form>
        <div v-if="plans.length" class="table-scroll">
          <table>
            <thead><tr><th>变更</th><th>生效时间</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="item in plans" :key="item.id">
                <td>{{ planLabels[item.kind] ?? item.kind }} {{ seats.find(seat => seat.seatId === item.seatId)?.code }}
                  <span v-if="item.opensAt && item.closesAt">{{ item.opensAt.slice(0, 5) }}–{{ item.closesAt.slice(0, 5) }}</span>
                </td>
                <td>{{ schoolTime(item.effectiveAt) }}</td>
                <td>
                  <button v-if="Date.parse(item.effectiveAt) > Date.parse(now)" class="button small danger"
                    @click="submit('CANCEL_PLAN', { roomId, planId: item.id })">撤销计划</button>
                  <span v-else>已生效</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <template v-if="data.systemAdmin">
      <section class="surface">
        <div class="section-heading"><h3>预约时长上限</h3><span>全校适用</span></div>
        <form class="filter-line" @submit.prevent="submit('LIMITS', limits)">
          <label class="field">个人（小时）<input v-model.number="limits.personalMaxHours" type="number" min="1" required /></label>
          <label class="field">整室（小时）<input v-model.number="limits.roomMaxHours" type="number" min="1" required /></label>
          <button class="button primary">保存上限</button>
        </form>
      </section>
      <section class="surface">
        <div class="section-heading"><h3>角色与教室授权</h3><span>{{ room?.name }}</span></div>
        <div class="filter-line">
          <label class="field">人员
            <select v-model="userId">
              <option v-for="item in data.staff" :key="item.userId" :value="item.userId">{{ item.displayName }} · {{ item.userId }}</option>
            </select>
          </label>
          <label class="field">角色
            <select v-model="role">
              <option v-for="item in ['ROOM_ADMIN', 'SYSTEM_ADMIN', 'TECHNICIAN']" :key="item" :value="item">{{ label(item) }}</option>
            </select>
          </label>
          <button class="button" :disabled="!person || (!hasRole && actorId === userId)"
            @click="submit(hasRole ? 'REVOKE_ROLE' : 'GRANT_ROLE', { userId, role })">
            {{ hasRole ? '撤销角色' : '授予角色' }}
          </button>
          <button v-if="room && role !== 'SYSTEM_ADMIN'" class="button primary"
            :disabled="!hasRole || (!hasGrant && actorId === userId)"
            @click="submit(hasGrant ? 'REVOKE_ROOM' : 'GRANT_ROOM', { roomId, userId, role })">
            {{ hasGrant ? '撤销本教室授权' : '授权本教室' }}
          </button>
        </div>
      </section>
    </template>
  </fieldset>
</template>

<style scoped>
.management { display: grid; gap: 16px; min-width: 0; margin: 0; padding: 0; border: 0; }
.management .field { flex: 1 1 145px; }
.management p.muted { padding-block: 9px; font-size: 14px; }
.management summary { padding: 13px 17px; border-top: 1px solid var(--line); color: var(--primary); font-size: 14px; cursor: pointer; }
</style>
