<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import WorkspacePageHeading from '../../../components/WorkspacePageHeading.vue'
import PlatformDelegationDialog from './PlatformDelegationDialog.vue'
import { useLatestQuery } from '../../../composables/useLatestQuery'
import { useReviewerSelectionWrite } from '../../../composables/useReviewerSelectionWrite'
import { CHANNEL_LABELS, PLATFORM_LABELS } from '../../../constants/policy'
import {
  findPlatformCandidates,
  readPlatformOwners,
  updatePlatformTeam,
} from '../../../api/admin-users'
const { data, error, loading, run } = useLatestQuery()
const {
  data: candidatePage,
  error: candidateError,
  loading: finding,
  run: find,
  clear,
} = useLatestQuery()
const { saving, needsReload, error: writeError, reset, run: write } = useReviewerSelectionWrite()
const current = ref(null)
const delegationTeam = ref(null)
const members = ref([])
const submitter = ref('')
const backups = ref([])
const reviewedMembers = ref('')
const reviewing = ref(false)
const query = ref('')
const applied = ref('')
const page = ref(1)
const channel = ref('')
const channels = [
  { label: '全部渠道', value: '' },
  ...Object.entries(CHANNEL_LABELS).map(([value, label]) => ({ label, value })),
]
const teams = computed(() =>
  (data.value ?? [])
    .filter((team) => !channel.value || team.perspective === channel.value)
    .map((team) => ({
      ...team,
      submitter: team.members.find(
        (m) => m.memberKind === 'SUBMITTER' && m.eligible !== false && m.canSubmit,
      ),
      currentName: team.members.find((m) => m.userId === team.currentSubmitterId)?.name,
      backupNames: team.members
        .filter((m) => m.memberKind === 'BACKUP')
        .map((m) => m.name)
        .join('、'),
      needsAdjustment: team.members.some((m) => m.eligible === false),
      commonMembers: team.members
        .filter((m) => m.memberKind === 'MEMBER')
        .map((m) => m.name)
        .join('、'),
    })),
)
const selectedIds = computed(() => new Set(members.value.map((member) => member.userId)))
const hasIneligible = computed(() => members.value.some((member) => member.eligible === false))
const submitterOptions = computed(() =>
  members.value.filter((member) => member.eligible !== false && member.canSubmit),
)
const backupOptions = computed(() =>
  submitterOptions.value.filter((m) => m.userId !== submitter.value),
)
watch(submitter, (id) => {
  backups.value = backups.value.filter((value) => value !== id)
})
const valid = computed(
  () =>
    !hasIneligible.value &&
    (!members.value.length || submitterOptions.value.some((m) => m.userId === submitter.value)),
)
const sameTeam = (a, b) => a.perspective === b.perspective && a.platformCode === b.platformCode
async function load() {
  await run(readPlatformOwners, { keepData: true })
  if (!data.value || loading.value) {
    return false
  }
  if (delegationTeam.value) {
    delegationTeam.value = data.value.find((t) => sameTeam(t, delegationTeam.value)) ?? null
  }
  return true
}
// 页面在截止秒之后重新读取服务端席位。浏览器时间只用于触发刷新。
watch(data, (rows, _, onCleanup) => {
  const deadlines = (rows ?? [])
    .filter((t) => t.activeDelegation)
    .map((t) => Date.parse(t.activeDelegation.endAt.replace(' ', 'T') + '+08:00') + 1000)
  if (!deadlines.length) {
    return
  }
  const delay = Math.min(...deadlines) - Date.now()
  const timer = setTimeout(load, Math.min(2147483647, Math.max(1000, delay)))
  onCleanup(() => clearTimeout(timer))
})
const teamLabel = (team) =>
  `${CHANNEL_LABELS[team.perspective]} · ${PLATFORM_LABELS[team.platformCode] ?? team.platformCode}`
void load()
function edit(team) {
  reset()
  reviewedMembers.value = ''
  current.value = team
  members.value = team.members.map((m) => ({ ...m }))
  submitter.value = team.submitter?.userId ?? ''
  backups.value = members.value.filter((m) => m.memberKind === 'BACKUP').map((m) => m.userId)
  query.value = ''
  applySearch()
}
function search() {
  return find((signal) => findPlatformCandidates(applied.value, page.value, signal))
}
function changePage(next) {
  page.value = next
  void search()
}
function applySearch() {
  applied.value = query.value.trim()
  changePage(1)
}
function select(person, checked) {
  const id = person.id
  if (checked && !selectedIds.value.has(id)) {
    members.value.push({
      userId: id,
      name: person.name,
      memberKind: 'MEMBER',
      canSubmit: person.canSubmit,
    })
  }
  if (!checked) {
    members.value = members.value.filter((m) => m.userId !== id)
    backups.value = backups.value.filter((value) => value !== id)
    if (submitter.value === id) {
      submitter.value = ''
    }
  }
}
async function save() {
  if (!current.value || !valid.value || reviewing.value) {
    return
  }
  reviewedMembers.value = ''
  await write(
    (signal) =>
      updatePlatformTeam(
        current.value,
        members.value.map((m) => ({
          userId: m.userId,
          memberKind:
            m.userId === submitter.value
              ? 'SUBMITTER'
              : backups.value.includes(m.userId)
                ? 'BACKUP'
                : 'MEMBER',
        })),
        signal,
      ),
    () => {
      closeEditor()
      ElMessage.success('平台分工已保存')
      void load()
    },
  )
  if (needsReload.value) {
    await reviewTeam()
  }
}
async function reviewTeam() {
  if (reviewing.value || !current.value) {
    return
  }
  const editedTeam = current.value
  reviewing.value = true
  try {
    if (!(await load()) || current.value !== editedTeam) {
      return
    }
    const latest = data.value.find((t) => sameTeam(t, current.value))
    if (!latest) {
      return
    }
    const kinds = { SUBMITTER: '主办', BACKUP: '备班候选', MEMBER: '共同成员' }
    const names = latest.members.map((m) => m.name + '（' + kinds[m.memberKind] + '）').join('、')
    reviewedMembers.value = `${writeError.value} 服务端当前分工为${names || '空'}。核对后可再次保存上方选择。`
    current.value = latest
    reset()
  } finally {
    reviewing.value = false
  }
}
function closeEditor() {
  current.value = null
  clear()
  if (needsReload.value) {
    void load()
  }
}
function delegationSaved() {
  delegationTeam.value = null
  void load()
}
</script>
<template>
  <section class="team-page">
    <header class="workspace-page-banner">
      <WorkspacePageHeading title="平台分工" icon="users" />
    </header>
    <section class="team-panel" aria-label="渠道平台名单" v-loading="loading">
      <el-alert v-if="error" :title="error.message" type="error" :closable="false">
        <el-button link @click="load">重新读取</el-button>
      </el-alert>
      <template v-else>
        <div class="team-toolbar">
          <el-segmented v-model="channel" :options="channels" aria-label="按渠道筛选" />
          <span v-if="data">{{ teams.length }} 个平台</span>
        </div>
        <table v-if="teams.length" class="team-list" aria-label="平台人员分工">
          <thead>
            <tr>
              <th scope="col">渠道 / 平台</th>
              <th scope="col">日常主办</th>
              <th scope="col">当前提交人</th>
              <th scope="col">备班候选</th>
              <th scope="col">共同成员</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in teams" :key="row.perspective + '/' + row.platformCode">
              <th scope="row" class="team-identity">
                <el-tag
                  :type="row.perspective === 'BILLION' ? 'primary' : 'info'"
                  effect="plain"
                  size="small"
                >
                  {{ CHANNEL_LABELS[row.perspective] }}
                </el-tag>
                <strong>{{ PLATFORM_LABELS[row.platformCode] ?? row.platformCode }}</strong>
              </th>
              <td data-label="日常主办">{{ row.submitter?.name ?? '待指定' }}</td>
              <td data-label="当前提交人">
                <span>
                  {{ row.currentName || '待分配' }}
                  <small v-if="row.activeDelegation" class="shift-deadline">
                    替班至 {{ row.activeDelegation.endAt.replace('T', ' ') }}
                  </small>
                </span>
              </td>
              <td data-label="备班候选">{{ row.backupNames || '—' }}</td>
              <td data-label="共同成员">{{ row.commonMembers || '—' }}</td>
              <td class="team-actions">
                <el-button
                  link
                  type="primary"
                  :aria-label="'分配 ' + teamLabel(row)"
                  @click="edit(row)"
                >
                  {{ row.needsAdjustment ? '调整分工' : '分配' }}
                </el-button>
                <el-button
                  link
                  type="primary"
                  :aria-label="'替班管理 ' + teamLabel(row)"
                  @click="delegationTeam = row"
                >
                  替班
                </el-button>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-else-if="!loading">尚无可用平台</p>
      </template>
    </section>
    <PlatformDelegationDialog
      v-if="delegationTeam"
      :team="delegationTeam"
      :label="teamLabel(delegationTeam)"
      :refresh="load"
      @close="delegationTeam = null"
      @saved="delegationSaved"
    />
    <el-dialog
      :model-value="!!current"
      title="分配运营成员"
      class="team-editor"
      width="min(760px, calc(100% - 24px))"
      align-center
      append-to-body
      :close-on-click-modal="false"
      :show-close="!saving"
      :close-on-press-escape="!saving"
      @update:model-value="!$event && !saving && closeEditor()"
    >
      <template #header="{ titleId, titleClass }">
        <h2 :id="titleId" :class="titleClass">分配运营成员</h2>
        <p v-if="current" class="editor-context">{{ teamLabel(current) }}</p>
      </template>
      <template v-if="current">
        <div class="editor-columns">
          <section class="editor-panel" aria-labelledby="platform-candidates-title">
            <h3 id="platform-candidates-title">可选运营</h3>
            <form class="candidate-search" @submit.prevent="applySearch">
              <el-input
                v-model="query"
                aria-label="运营姓名或部门"
                placeholder="搜索姓名或部门"
                maxlength="128"
                :disabled="saving"
                clearable
                @clear="applySearch"
              />
              <el-button native-type="submit" :disabled="saving">查询</el-button>
            </form>
            <p v-if="finding" class="candidate-feedback" role="status">正在查找运营…</p>
            <el-alert
              v-else-if="candidateError"
              :title="candidateError.message"
              type="error"
              :closable="false"
              show-icon
            >
              <el-button link @click="search">重试查询</el-button>
            </el-alert>
            <p v-else-if="!candidatePage?.items.length" class="candidate-feedback" role="status">
              暂无符合条件的运营
            </p>
            <div v-else class="candidate-list">
              <el-checkbox
                v-for="person in candidatePage.items"
                :key="person.id"
                class="candidate-row"
                :model-value="selectedIds.has(person.id)"
                :disabled="saving"
                @change="select(person, $event)"
              >
                <span class="candidate-person">
                  <strong>{{ person.name }}</strong>
                  <small>{{ person.department || '部门未填写' }}</small>
                </span>
                <small class="candidate-id">ID {{ person.id }}</small>
              </el-checkbox>
            </div>
            <el-pagination
              v-if="candidatePage?.total > 20"
              :current-page="page"
              :page-size="20"
              :total="candidatePage.total"
              :pager-count="5"
              :disabled="saving"
              class="candidate-pagination"
              size="small"
              layout="prev, pager, next"
              @update:current-page="changePage"
            />
          </section>

          <section class="editor-panel assignment-panel" aria-labelledby="platform-members-title">
            <h3 id="platform-members-title">
              已选成员
              <span>{{ members.length }} 人</span>
            </h3>
            <div v-if="members.length" class="team-selection">
              <el-tag
                v-for="member in members"
                :key="member.userId"
                :type="member.eligible === false ? 'danger' : 'info'"
                :closable="!saving"
                effect="plain"
                @close="select({ id: member.userId }, false)"
              >
                {{ member.name }} · {{ member.userId }}
                <template v-if="member.eligible === false">（资格已变更）</template>
              </el-tag>
            </div>
            <p v-else class="member-empty">请从可选运营中勾选成员。</p>
            <el-alert
              v-if="hasIneligible"
              title="移除资格已变更的成员后再保存。"
              type="warning"
              :closable="false"
              show-icon
            />
            <el-form label-position="top" :disabled="saving" class="submitter-form">
              <el-form-item label="日常主办">
                <el-select
                  v-model="submitter"
                  aria-label="日常主办"
                  :placeholder="members.length ? '从有提交权限的成员中选择' : '请先选择运营成员'"
                  :disabled="!submitterOptions.length"
                >
                  <el-option
                    v-for="member in submitterOptions"
                    :key="member.userId"
                    :value="member.userId"
                    :label="member.name + ' · ' + member.userId"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="备班候选">
                <el-select
                  v-model="backups"
                  aria-label="备班候选"
                  multiple
                  :disabled="!backupOptions.length"
                  placeholder="选择可临时替班的运营"
                >
                  <el-option
                    v-for="m in backupOptions"
                    :key="m.userId"
                    :value="m.userId"
                    :label="m.name + ' · ' + m.userId"
                  />
                </el-select>
              </el-form-item>
              <p v-if="members.length && !submitterOptions.length" class="submitter-hint">
                请勾选至少一位有政策提交权限的运营。
              </p>
              <p v-else class="submitter-hint">备班候选仅在管理员启用的替班时段内可提报。</p>
            </el-form>
          </section>
        </div>
        <el-alert
          v-if="writeError || reviewedMembers"
          class="team-write-error"
          :title="writeError || reviewedMembers"
          type="warning"
          :closable="false"
          show-icon
        >
          <el-button v-if="needsReload" link :loading="reviewing" @click="reviewTeam">
            重新读取分工
          </el-button>
        </el-alert>
      </template>
      <template #footer>
        <el-button :disabled="saving" @click="closeEditor">取消</el-button>
        <el-button
          type="primary"
          :disabled="!valid || needsReload || reviewing"
          :loading="saving"
          @click="save"
        >
          保存分工
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>
<style scoped>
.team-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
.team-panel {
  container-type: inline-size;
  min-width: 0;
  padding: 16px 18px;
  background: white;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.team-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin-bottom: 14px;
  color: #53667f;
  font-size: 13px;
}
.team-list {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
  font-size: 14px;
}
.team-list th,
.team-list td {
  padding: 9px 10px;
  border-bottom: 1px solid var(--erp-border);
  overflow-wrap: anywhere;
}
.team-list thead {
  background: var(--erp-subtle);
  color: #425775;
  font-weight: 600;
}
.team-identity .el-tag {
  margin-right: 6px;
}
.team-actions {
  white-space: nowrap;
}
.shift-deadline {
  display: block;
  color: #53667f;
  font-size: 12px;
}
:global(.team-editor.el-dialog) {
  --el-dialog-padding-primary: 20px;
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 24px);
  border-radius: 12px;
}
:global(.team-editor .el-dialog__body) {
  min-height: 0;
  overflow-y: auto;
}
:global(.team-editor .el-dialog__title) {
  margin: 0;
  color: #203651;
  font-size: 18px;
  font-weight: 650;
}
.editor-context {
  margin: 4px 0 0;
  color: #53667f;
  font-size: 13px;
}
.editor-columns {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}
.editor-panel {
  min-width: 0;
  padding: 14px;
  border: 1px solid #e1e7ef;
  border-radius: 8px;
}
.editor-panel h3 {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  margin: 0 0 12px;
  color: #223751;
  font-size: 14px;
}
.editor-panel h3 span,
.member-empty,
.submitter-hint {
  color: #53667f;
  font-size: 12px;
  font-weight: 400;
}
.candidate-search {
  display: flex;
  gap: 8px;
  margin-bottom: 10px;
}
.candidate-search .el-input {
  min-width: 0;
}
.candidate-list {
  display: grid;
  max-height: min(288px, 37dvh);
  overflow-y: auto;
  border: 1px solid #e1e7ef;
  border-radius: 6px;
}
.candidate-row {
  min-width: 0;
  min-height: 48px;
  height: auto;
  margin: 0;
  padding: 8px 10px;
  white-space: normal;
}
.candidate-row + .candidate-row {
  border-top: 1px solid #e9eef5;
}
.candidate-row:hover,
.candidate-row:focus-within,
.candidate-row.is-checked {
  background: #f2f7ff;
}
.candidate-row :deep(.el-checkbox__label) {
  display: flex;
  flex: 1;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  gap: 2px 8px;
  overflow-wrap: anywhere;
}
.candidate-person {
  display: grid;
  gap: 2px;
}
.candidate-person strong {
  color: #223751;
  font-size: 13px;
}
.candidate-person small,
.candidate-id {
  color: #596c84;
  font-size: 12px;
}
.candidate-id {
  font-variant-numeric: tabular-nums;
}
.candidate-pagination {
  justify-content: flex-end;
  margin-top: 8px;
}
.candidate-feedback {
  margin: 0;
  padding: 20px 8px;
  color: #596c84;
  text-align: center;
}
.assignment-panel {
  background: #f7f9fd;
}
.team-selection {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.team-selection .el-tag {
  max-width: 100%;
  height: auto;
  min-height: 24px;
  white-space: normal;
  overflow-wrap: anywhere;
}
.member-empty {
  margin: 0;
  padding: 10px;
  border: 1px dashed #d9e3ef;
  border-radius: 6px;
  background: #fff;
}
.submitter-form {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid #e1e7ef;
}
.submitter-form .el-form-item {
  margin-bottom: 6px;
}
.submitter-form .el-select {
  width: 100%;
}
.submitter-hint {
  margin: 0;
  line-height: 1.6;
}
.team-write-error,
.assignment-panel .el-alert {
  margin-top: 10px;
}
@container (max-width: 650px) {
  .team-list,
  .team-list tbody {
    display: block;
  }
  .team-list thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
  .team-list tr {
    display: grid;
    gap: 5px;
    border-top: 1px solid var(--erp-border);
    padding: 10px 0;
  }
  .team-list td,
  .team-list th {
    padding: 0;
    border: 0;
  }
  .team-list td[data-label] {
    display: grid;
    grid-template-columns: 6em minmax(0, 1fr);
  }
  .team-list td[data-label]::before {
    content: attr(data-label);
    color: #53667f;
  }
  .team-actions {
    text-align: right;
  }
}
@media (max-width: 660px) {
  .team-panel {
    padding: 12px;
  }
  :global(.team-editor.el-dialog) {
    --el-dialog-padding-primary: 14px;
  }
  .editor-columns {
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
  }
}
</style>
