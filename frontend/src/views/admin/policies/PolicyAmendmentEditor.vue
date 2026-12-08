<script setup>
import { computed, nextTick, onScopeDispose, ref, shallowRef, watch } from 'vue'
import AppIcon from '../../../components/AppIcon.vue'
import { createRequestId } from '../../../utils/request-id'
import {
  amendmentChanges,
  amendmentValue,
  periodFields,
  readAmendment,
  sameFieldValue,
} from './policy-amendment-draft'
import PolicyAmendmentScope from './PolicyAmendmentScope.vue'
import PolicyAmendmentField from './PolicyAmendmentField.vue'
import PolicyAmendmentCard from './PolicyAmendmentCard.vue'

const props = defineProps({
  detail: { type: Object, required: true },
  previewChange: { type: Function, required: true },
  confirmScope: { type: Function, required: true },
  saveChange: { type: Function, required: true },
  reloadDetail: { type: Function, required: true },
})
const emit = defineEmits(['close', 'saved'])
const base = shallowRef(readAmendment(props.detail))
const draft = ref({ ...base.value.values })
const changes = computed(() => amendmentChanges(base.value, draft.value))
const stage = ref(base.value.canAmend ? 'edit' : 'unavailable')
const busy = ref('')
const message = ref(base.value.canAmend ? '' : '当前政策或账户没有修改资格。')
const scope = shallowRef(null)
const confirmation = shallowRef(null)
const choices = ref(new Map())
const latest = shallowRef(null)
let rememberedChoices = new Map()
let attempt
const controller = new AbortController()
onScopeDispose(() => controller.abort())
const editable = computed(() => stage.value === 'edit' && !busy.value)
const canProceed = computed(
  () => editable.value && !changes.value.error && changes.value.changes.length > 0,
)
const reviewing = computed(() => ['scope', 'cover'].includes(stage.value))
const heading = ref(null)
// 同一弹窗内切换核对步骤时，长单从下一步标题开始阅读。
watch(stage, async (next) => {
  if (next === 'saved') {
    return
  }
  await nextTick()
  const body = heading.value?.closest('.el-dialog')?.querySelector('.el-dialog__body')
  if (body) {
    body.scrollTop = 0
  }
  heading.value?.focus({ preventScroll: true })
})
function locateError() {
  heading.value?.closest('.el-dialog')?.querySelector('[aria-invalid="true"]')?.focus()
}
const selections = computed(() =>
  (scope.value?.segments ?? [])
    .filter(({ selectable }) => selectable)
    .map(({ key }) => ({
      key,
      selectedPolicyIds: choices.value.get(key) ?? [],
    })),
)
const canConfirm = computed(
  () =>
    stage.value === 'scope' &&
    !busy.value &&
    selections.value.every(({ selectedPolicyIds }) => selectedPolicyIds.length),
)
const comparison = computed(() => {
  if (!latest.value) {
    return []
  }
  return base.value.fields.flatMap((input) => {
    const original = base.value.values[input.id]
    if (!Object.hasOwn(latest.value.values, input.id)) {
      return []
    }
    const current = latest.value.values[input.id]
    const edited = !sameFieldValue(input, original, draft.value[input.id])
    if (!edited && sameFieldValue(input, original, current)) {
      return []
    }
    return [{ input, original, current, proposed: edited ? draft.value[input.id] : current }]
  })
})

function update(input, value) {
  if (editable.value) {
    draft.value[input.id] = value
    message.value = ''
  }
}
function close() {
  if (busy.value !== 'save' && !controller.signal.aborted) {
    controller.abort()
    emit('close')
  }
}
async function request(kind, task) {
  if (busy.value || controller.signal.aborted) {
    return
  }
  busy.value = kind
  message.value = ''
  try {
    await task(controller.signal)
  } catch (cause) {
    if (controller.signal.aborted) {
      return
    }
    message.value = cause.message
    if (cause.status === 409) {
      if (scope.value) {
        // 只对业务明细仍完全一致的时段带回勾选，确认凭据必须重新获取。
        rememberedChoices = new Map(
          scope.value.segments
            .filter(({ selectable }) => selectable)
            .map((row) => [JSON.stringify(row), choices.value.get(row.key)]),
        )
      }
      attempt = undefined
      clearScope()
      stage.value = 'conflict'
    } else if ([401, 403, 404].includes(cause.status)) {
      stage.value = 'unavailable'
    }
  } finally {
    busy.value = ''
  }
}
async function preview() {
  if (!canProceed.value || !changes.value.timeChanged) {
    return
  }
  await request('preview', async (signal) => {
    const result = await props.previewChange(changes.value.body, signal)
    if (signal.aborted) {
      return
    }
    if (!result?.scopeToken || !Array.isArray(result.segments)) {
      throw new Error('叠加范围未能完整读取，请重试。')
    }
    scope.value = result
    choices.value = new Map(
      result.segments
        .filter(({ selectable }) => selectable)
        .map((row) => [
          row.key,
          rememberedChoices.get(JSON.stringify(row)) ?? [...row.selectedPolicyIds],
        ]),
    )
    rememberedChoices.clear()
    stage.value = 'scope'
  })
}
function select(row, id, checked) {
  if (stage.value !== 'scope' || busy.value || !row.selectable) {
    return
  }
  const selected = new Set(choices.value.get(row.key))
  if (checked) {
    for (const group of row.groups) {
      if (group.policyIds.includes(id)) {
        group.policyIds.forEach((other) => selected.delete(other))
      }
    }
    selected.add(id)
  } else {
    selected.delete(id)
  }
  choices.value.set(
    row.key,
    row.candidates
      .filter((candidate) => selected.has(candidate.id))
      .map((candidate) => candidate.id),
  )
}
function scopeBody() {
  return { ...changes.value.body, scopeToken: scope.value.scopeToken, selections: selections.value }
}
async function confirm() {
  if (!canConfirm.value) {
    return
  }
  await request('confirm', async (signal) => {
    const result = await props.confirmScope(scopeBody(), signal)
    if (signal.aborted) {
      return
    }
    if (!result?.confirmationToken || !Array.isArray(result.segments)) {
      throw new Error('执行名单未能确认，请重试。')
    }
    confirmation.value = result
    stage.value = 'cover'
  })
}
function clearScope() {
  scope.value = null
  confirmation.value = null
  choices.value = new Map()
}
function returnToEdit() {
  if (busy.value) {
    return
  }
  clearScope()
  message.value = ''
  stage.value = 'edit'
}
async function reload() {
  if (stage.value !== 'conflict') {
    return
  }
  await request('reload', async (signal) => {
    const detail = await props.reloadDetail(signal)
    if (signal.aborted) {
      return
    }
    if (
      detail?.policy?.id !== base.value.policyId ||
      detail.policy.submissionVersion !== base.value.submissionVersion
    ) {
      message.value = '重新读取的政策或提交轮次与本次编辑不符。'
      stage.value = 'unavailable'
      return
    }
    const next = readAmendment(detail)
    if (
      !next.canAmend ||
      changes.value.changes.some((input) => !Object.hasOwn(next.values, input.id))
    ) {
      message.value = '办理资格或原补贴方案已变化，请关闭窗口查看政策详情。'
      stage.value = 'unavailable'
      return
    }
    if (next.recordVersion < base.value.recordVersion) {
      throw new Error('读取的记录版本已过期，请重新读取最新版本。')
    }
    latest.value = next
    stage.value = 'rebase'
  })
}
function acceptLatest() {
  if (stage.value !== 'rebase' || busy.value) {
    return
  }
  const nextDraft = { ...latest.value.values }
  for (const input of changes.value.changes) {
    nextDraft[input.id] = draft.value[input.id]
  }
  base.value = latest.value
  draft.value = nextDraft
  latest.value = null
  returnToEdit()
}
async function save() {
  if (changes.value.timeChanged ? stage.value !== 'cover' : !canProceed.value) {
    return
  }
  const body = changes.value.timeChanged
    ? { ...scopeBody(), confirmationToken: confirmation.value.confirmationToken }
    : changes.value.body
  await request('save', async (signal) => {
    const signature = JSON.stringify(body)
    if (attempt?.signature !== signature) {
      attempt = { signature, key: createRequestId() }
    }
    await props.saveChange(body, attempt.key, signal)
    if (!signal.aborted) {
      stage.value = 'saved'
      emit('saved')
    }
  })
}
</script>

<template>
  <el-dialog
    :model-value="true"
    title="修改已批政策"
    class="policy-amendment-dialog"
    width="min(920px, calc(100% - 24px))"
    align-center
    :close-on-click-modal="false"
    :close-on-press-escape="busy !== 'save'"
    :show-close="busy !== 'save'"
    @close="close"
  >
    <template #header="{ titleId, titleClass }">
      <div class="amendment-heading">
        <span class="heading-icon"><AppIcon name="document" :size="22" /></span>
        <div>
          <h2 :id="titleId" ref="heading" tabindex="-1" :class="titleClass">修改已批政策</h2>
          <p class="amendment-target">
            <span>
              政策单号
              <strong>{{ base.policyCode }}</strong>
            </span>
            <span>第 {{ base.submissionVersion }} 轮</span>
          </p>
        </div>
      </div>
    </template>
    <template v-if="reviewing">
      <section class="amendment-section" aria-label="本次修改">
        <div class="section-heading">
          <h3>{{ stage === 'cover' ? '确认覆盖以下修改' : '本次修改' }}</h3>
        </div>
        <table class="amendment-differences" aria-label="修改前后对照">
          <thead>
            <tr>
              <th scope="col">修改字段</th>
              <th scope="col">修改前</th>
              <th scope="col">修改后</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="input in changes.changes" :key="input.id">
              <th scope="row">
                {{ input.label }}
                <small v-if="input.context">{{ input.context }}</small>
              </th>
              <td>{{ amendmentValue(input, base.values[input.id]) }}</td>
              <td>{{ amendmentValue(input, draft[input.id]) }}</td>
            </tr>
          </tbody>
        </table>
      </section>
      <div class="amendment-section scope-panel">
        <PolicyAmendmentScope
          :scope="stage === 'cover' ? confirmation : scope"
          :choices="choices"
          :confirmed="stage === 'cover'"
          :disabled="!!busy"
          @select="select"
        />
      </div>
    </template>
    <section v-else-if="stage === 'rebase'" class="amendment-section" aria-label="版本核对">
      <div class="section-heading"><h3>核对最新版本</h3></div>
      <p>当前记录版本 {{ latest.recordVersion }}。请核对下列拟采用值，其他字段沿用最新版本。</p>
      <article
        v-for="{ input, original, current, proposed } in comparison"
        :key="input.id"
        class="rebase-item"
      >
        <small v-if="input.context">{{ input.context }}</small>
        <h4>{{ input.label }}</h4>
        <dl class="amendment-comparison">
          <div>
            <dt>编辑前</dt>
            <dd>{{ amendmentValue(input, original) }}</dd>
          </div>
          <div>
            <dt>最新值</dt>
            <dd>{{ amendmentValue(input, current) }}</dd>
          </div>
          <div>
            <dt>拟采用</dt>
            <dd>{{ amendmentValue(input, proposed) }}</dd>
          </div>
        </dl>
      </article>
    </section>
    <template v-else>
      <section class="amendment-section" aria-label="政策有效期">
        <div class="section-heading">
          <h3>政策有效期</h3>
          <small>北京时间，含起止秒</small>
        </div>
        <div class="period-fields">
          <template v-for="(input, index) in periodFields" :key="input.id">
            <span v-if="index" class="period-to" aria-hidden="true">至</span>
            <PolicyAmendmentField
              :input="input"
              :original="base.values[input.id]"
              :model-value="draft[input.id]"
              :disabled="!editable"
              :error="changes.errorField === input.id ? changes.error : ''"
              @update:model-value="update(input, $event)"
            />
          </template>
        </div>
      </section>
      <section class="amendment-section" aria-label="商品及补贴">
        <div class="section-heading">
          <h3>商品及补贴</h3>
          <small>共 {{ base.cards.length }} 张商品卡</small>
        </div>
        <PolicyAmendmentCard
          v-for="(card, index) in base.cards"
          :key="card.key"
          :card="card"
          :position="index + 1"
          :values="base.values"
          :draft="draft"
          :disabled="!editable"
          :error="changes.error"
          :error-field="changes.errorField"
          @edit="update"
        />
      </section>
    </template>
    <template #footer>
      <p v-if="message" role="alert" class="amendment-error">{{ message }}</p>
      <div class="amendment-footer">
        <div class="amendment-feedback">
          <span role="status" aria-label="修改状态" :class="{ pending: changes.changes.length }">
            {{ changes.changes.length ? '已修改 ' + changes.changes.length + ' 项' : '尚未修改' }}
          </span>
          <button
            v-if="stage === 'edit' && changes.error"
            type="button"
            class="locate-error"
            @click="locateError"
          >
            查看填写错误
          </button>
          <small v-else-if="stage === 'edit' && changes.timeChanged">改期需确认叠加范围</small>
        </div>
        <div class="amendment-actions">
          <el-button :disabled="busy === 'save'" @click="close">
            {{ stage === 'unavailable' ? '关闭' : '取消' }}
          </el-button>
          <el-button v-if="reviewing" :disabled="!!busy" @click="returnToEdit">返回编辑</el-button>
          <el-button
            v-if="stage === 'edit' && changes.timeChanged"
            type="primary"
            :loading="busy === 'preview'"
            :disabled="!canProceed"
            @click="preview"
          >
            核对叠加范围
          </el-button>
          <el-button
            v-else-if="stage === 'edit'"
            type="primary"
            :loading="busy === 'save'"
            :disabled="!canProceed"
            @click="save"
          >
            保存修改
          </el-button>
          <el-button
            v-else-if="stage === 'scope'"
            type="primary"
            :loading="busy === 'confirm'"
            :disabled="!canConfirm"
            @click="confirm"
          >
            确认叠加范围
          </el-button>
          <el-button
            v-else-if="stage === 'cover'"
            type="primary"
            :loading="busy === 'save'"
            :disabled="!!busy"
            @click="save"
          >
            确认覆盖并保存
          </el-button>
          <el-button
            v-else-if="stage === 'conflict'"
            type="primary"
            :loading="busy === 'reload'"
            :disabled="!!busy"
            @click="reload"
          >
            读取最新版本
          </el-button>
          <el-button v-else-if="stage === 'rebase'" type="primary" @click="acceptLatest">
            采用最新版本继续编辑
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style>
.policy-amendment-dialog.el-dialog {
  --el-dialog-padding-primary: 0px;
  --el-dialog-border-radius: 8px;
  display: grid;
  grid-template-rows: auto minmax(0, 1fr) auto;
  max-height: calc(100dvh - 32px);
  overflow: hidden;
}
.policy-amendment-dialog .el-dialog__header {
  padding: 15px 52px 15px 22px;
  border-bottom: 1px solid var(--erp-border);
}
.policy-amendment-dialog .el-dialog__headerbtn {
  top: 12px;
  right: 10px;
  width: 36px;
  height: 36px;
}
.policy-amendment-dialog .el-dialog__body {
  min-height: 0;
  min-width: 0;
  overflow: auto;
  overscroll-behavior: contain;
  overflow-wrap: anywhere;
  padding: 16px 20px;
  background: var(--erp-subtle);
}
.policy-amendment-dialog .el-dialog__footer {
  border-top: 1px solid var(--erp-border);
  padding: 12px 20px;
}
@media (max-width: 600px) {
  .policy-amendment-dialog.el-dialog {
    max-height: calc(100dvh - 16px);
  }
  .policy-amendment-dialog .el-dialog__header {
    padding: 12px 46px 12px 14px;
  }
  .policy-amendment-dialog .el-dialog__body {
    padding: 10px;
  }
  .policy-amendment-dialog .el-dialog__footer {
    padding: 10px 12px;
  }
}
</style>

<style scoped>
.amendment-heading,
.amendment-target,
.section-heading,
.amendment-footer,
.amendment-feedback,
.amendment-actions {
  display: flex;
  align-items: center;
}
.amendment-heading {
  gap: 12px;
}
.heading-icon {
  display: grid;
  width: 40px;
  height: 40px;
  place-items: center;
  flex: none;
  border-radius: 8px;
  background: var(--el-color-primary-light-9);
  color: var(--erp-primary);
}
.amendment-heading h2 {
  margin: 0;
  color: #202d41;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
}
.amendment-heading h2:focus {
  outline: none;
}
.amendment-target,
.section-heading small,
.amendment-feedback,
.rebase-item small {
  color: var(--erp-muted);
  font-size: 12px;
}
.amendment-target {
  flex-wrap: wrap;
  gap: 2px 10px;
  margin: 3px 0 0;
}
.amendment-target strong {
  color: #40526a;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.amendment-target span + span {
  padding-left: 10px;
  border-left: 1px solid var(--erp-border);
}
.amendment-section {
  padding: 15px 17px;
  background: white;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.amendment-section + .amendment-section {
  margin-top: 12px;
}
.section-heading {
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin-bottom: 12px;
}
.section-heading h3,
.scope-panel :deep(.scope-heading h3) {
  color: #25334b;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
}
.period-fields {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}
.period-to {
  margin-top: 23px;
  line-height: 36px;
  font-size: 12px;
  color: var(--erp-muted);
}
.scope-panel :deep(.amendment-scope) {
  margin-top: 0;
}
.amendment-differences {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  text-align: left;
  line-height: 1.5;
}
.amendment-differences :is(th, td) {
  padding: 8px 10px;
  vertical-align: top;
  overflow-wrap: anywhere;
}
.amendment-differences thead th {
  background: var(--erp-subtle);
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 500;
}
.amendment-differences tbody th {
  color: #25334b;
  font-weight: 500;
}
.amendment-differences tbody :is(td, th) {
  border-bottom: 1px solid var(--erp-border);
}
.amendment-differences td {
  font-variant-numeric: tabular-nums;
}
.amendment-differences td:last-child {
  color: var(--erp-primary);
  font-weight: 600;
}
.amendment-differences small {
  display: block;
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 400;
}
.rebase-item {
  padding: 12px 0;
  border-bottom: 1px solid var(--erp-border);
}
.rebase-item h4 {
  margin: 0;
}
.amendment-comparison {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(130px, 100%), 1fr));
  gap: 8px 12px;
  margin: 6px 0 0;
}
.amendment-comparison dt {
  color: var(--erp-muted);
  font-size: 12px;
}
.amendment-comparison dd {
  margin: 2px 0 0;
}
.amendment-footer {
  justify-content: space-between;
  gap: 8px 16px;
  flex-wrap: wrap;
}
.amendment-feedback {
  flex-wrap: wrap;
  gap: 4px 10px;
  text-align: start;
}
.amendment-feedback .pending {
  color: var(--erp-primary);
  font-weight: 600;
}
.amendment-feedback small {
  font-size: 12px;
}
.locate-error {
  padding: 2px 0;
  border: 0;
  background: transparent;
  color: var(--el-color-danger-dark-2);
  text-decoration: underline;
}
.amendment-actions {
  margin-left: auto;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 6px 8px;
}
.amendment-actions > .el-button {
  margin: 0;
}
.amendment-error {
  margin: 0 0 8px;
  color: var(--el-color-danger-dark-2);
  text-align: start;
}
@media (max-width: 600px) {
  .amendment-section {
    padding: 12px;
  }
  .amendment-section + .amendment-section {
    margin-top: 10px;
  }
  .period-fields {
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
  }
  .period-to {
    display: none;
  }
  .amendment-differences :is(th, td) {
    padding: 7px 5px;
    font-size: 12px;
  }
  .amendment-actions {
    gap: 5px;
  }
}
</style>
