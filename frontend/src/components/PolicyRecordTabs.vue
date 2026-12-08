<script setup>
import { computed } from 'vue'
import { executionClosureAttachmentUrl, timeChangeAttachmentUrl } from '../api/policy-reviews'
import { EXECUTION_ACTION_LABELS } from '../constants/policy'
import { policyTime } from '../utils/policy-adapter'
import AppIcon from './AppIcon.vue'
import AttachmentDownload from './AttachmentDownload.vue'

const props = defineProps({
  policyId: { type: String, required: true },
  submissionVersion: { type: Number, required: true },
  timeHistory: Object,
  executionClosure: Object,
  currentLabel: { type: String, default: '当前申请' },
})
const active = defineModel({ type: String, default: 'current' })
const time = (value) => policyTime(value).replace('T', ' ')
const closureTabLabel = computed(() =>
  props.executionClosure?.action === 'TERMINATE' ? '终止记录' : '撤销记录',
)
const directionLabels = { EXTEND: '延期', SHORTEN: '提前结束' }
const changeColumns = [
  { key: 'direction', label: '调整类型' },
  { key: 'previousEnd', label: '调整前截止', time: true },
  { key: 'actualEnd', label: '调整后截止', time: true },
  { key: 'effectiveAt', label: '调整生效首秒', time: true },
  { key: 'actorName', label: '办理人' },
  { key: 'changedAt', label: '办理时间', time: true },
]
const changes = computed(() =>
  (props.timeHistory?.changes ?? []).filter((item) =>
    Object.hasOwn(directionLabels, item.direction),
  ),
)
</script>

<template>
  <el-tabs v-model="active" class="policy-record-tabs">
    <slot name="before" />
    <el-tab-pane :label="currentLabel" name="current">
      <slot v-if="active === 'current'" />
    </el-tab-pane>
    <el-tab-pane label="时间调整记录" name="timeHistory">
      <section v-if="active === 'timeHistory'" class="policy-records" aria-label="时间调整记录">
        <el-empty v-if="!changes.length" description="暂无时间调整记录" :image-size="60" />
        <div v-else class="record-panel">
          <header class="record-bar">
            <h3>
              <AppIcon name="history" :size="16" />
              调整明细
            </h3>
            <span class="record-count">共 {{ changes.length }} 笔</span>
            <span class="record-zone">北京时间</span>
          </header>
          <table class="change-ledger" aria-label="时间调整明细">
            <thead>
              <tr>
                <th
                  v-for="column in changeColumns"
                  :key="column.key"
                  :class="column.key"
                  scope="col"
                >
                  {{ column.label }}
                </th>
              </tr>
            </thead>
            <tbody v-for="change in changes" :key="change.id">
              <tr class="change-values">
                <td v-for="column in changeColumns" :key="column.key" :class="column.key">
                  <span class="cell-label" aria-hidden="true">{{ column.label }}</span>
                  <el-tag
                    v-if="column.key === 'direction'"
                    :type="change.direction === 'EXTEND' ? 'primary' : 'warning'"
                    size="small"
                    class="record-status"
                  >
                    {{ directionLabels[change.direction] }}
                  </el-tag>
                  <time v-else-if="column.time" :datetime="change[column.key]">
                    {{ time(change[column.key]) }}
                  </time>
                  <span v-else>{{ change[column.key] }}</span>
                </td>
              </tr>
              <tr class="change-notes-row">
                <td :colspan="changeColumns.length">
                  <dl class="change-notes">
                    <div class="change-reason">
                      <dt>调整原因</dt>
                      <dd>{{ change.reason }}</dd>
                    </div>
                    <div v-if="change.requestedEnd && change.requestedEnd !== change.actualEnd">
                      <dt>申请截止</dt>
                      <dd>
                        <time :datetime="change.requestedEnd">{{ time(change.requestedEnd) }}</time>
                      </dd>
                    </div>
                    <div v-if="change.sourcePolicyCode">
                      <dt>来源单号</dt>
                      <dd>{{ change.sourcePolicyCode }}</dd>
                    </div>
                    <div v-if="change.attachmentInfo?.length">
                      <dt>证明文件</dt>
                      <dd class="record-files">
                        <AttachmentDownload
                          v-for="file in change.attachmentInfo"
                          :key="file.id"
                          :url="
                            timeChangeAttachmentUrl(policyId, submissionVersion, change.id, file.id)
                          "
                          :filename="file.originalName"
                        />
                      </dd>
                    </div>
                  </dl>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </el-tab-pane>
    <el-tab-pane :label="closureTabLabel" name="executionClosure">
      <section
        v-if="active === 'executionClosure'"
        class="policy-records"
        :aria-label="closureTabLabel"
      >
        <el-empty
          v-if="!executionClosure"
          :description="'暂无' + closureTabLabel"
          :image-size="60"
        />
        <article v-else class="record-panel">
          <header class="record-bar closure-summary">
            <h3>
              <AppIcon name="document" :size="16" />
              办理结果
            </h3>
            <el-tag
              :type="executionClosure.action === 'CANCEL' ? 'info' : 'warning'"
              size="small"
              class="record-status"
            >
              已{{ EXECUTION_ACTION_LABELS[executionClosure.action] }}
            </el-tag>
            <span v-if="executionClosure.action === 'CANCEL'" class="record-impact">
              整轮政策已撤销，历史补贴查询已排除本轮。
            </span>
            <span v-else class="record-impact">
              <template v-if="timeHistory?.currentEnd">
                批准截止（含）{{ time(timeHistory.currentEnd) }}，
              </template>
              此前的执行历史可查。
            </span>
            <span class="record-zone">北京时间</span>
          </header>
          <dl class="closure-fields" aria-label="办理信息">
            <div>
              <dt>办理人</dt>
              <dd>{{ executionClosure.actorName }}</dd>
            </div>
            <div>
              <dt>办理时间</dt>
              <dd>
                <time :datetime="executionClosure.handledAt">
                  {{ time(executionClosure.handledAt) }}
                </time>
              </dd>
            </div>
            <div>
              <dt>{{ executionClosure.action === 'CANCEL' ? '撤销追溯起点' : '停止执行首秒' }}</dt>
              <dd>
                <time :datetime="executionClosure.effectiveAt">
                  {{ time(executionClosure.effectiveAt) }}
                </time>
              </dd>
            </div>
            <div>
              <dt>办理前截止</dt>
              <dd>
                <time :datetime="executionClosure.previousEnd">
                  {{ time(executionClosure.previousEnd) }}
                </time>
              </dd>
            </div>
            <div class="full-field">
              <dt>{{ EXECUTION_ACTION_LABELS[executionClosure.action] }}原因</dt>
              <dd>{{ executionClosure.reason }}</dd>
            </div>
            <div v-if="executionClosure.sourcePolicyCode" class="full-field">
              <dt>来源单号</dt>
              <dd>{{ executionClosure.sourcePolicyCode }}</dd>
            </div>
            <div v-if="executionClosure.attachmentInfo?.length" class="full-field">
              <dt>证明文件</dt>
              <dd class="record-files">
                <AttachmentDownload
                  v-for="file in executionClosure.attachmentInfo"
                  :key="file.id"
                  :url="
                    executionClosureAttachmentUrl(
                      policyId,
                      submissionVersion,
                      executionClosure.id,
                      file.id,
                    )
                  "
                  :filename="file.originalName"
                />
              </dd>
            </div>
          </dl>
        </article>
      </section>
    </el-tab-pane>
    <slot name="after" />
  </el-tabs>
</template>

<style scoped>
.policy-record-tabs {
  min-width: 0;
}
.policy-records {
  container-type: inline-size;
  padding-block: 12px;
  color: var(--el-text-color-primary);
  overflow-wrap: anywhere;
}
.record-panel {
  overflow: hidden;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
  background: var(--el-bg-color);
  font-size: 13px;
  line-height: 1.55;
}
.record-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
  min-height: 45px;
  padding: 10px 16px;
}
.record-bar h3 {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}
.record-bar h3 svg {
  color: var(--erp-primary);
}
.record-count,
.record-zone,
.cell-label,
.change-notes dt {
  color: var(--erp-muted);
  font-size: 12px;
}
.record-zone {
  margin-inline-start: auto;
}
.record-impact {
  color: var(--erp-muted);
}
.record-status {
  font-weight: 600;
}
.record-status.el-tag--warning {
  --el-tag-text-color: #80500c;
}
.record-status.el-tag--info {
  --el-tag-text-color: #4e5e73;
}
.record-panel time {
  font-variant-numeric: tabular-nums;
}
.change-ledger {
  width: 100%;
  table-layout: fixed;
  border-collapse: collapse;
  text-align: left;
}
.change-ledger th {
  padding: 8px 12px;
  border-block: 1px solid var(--erp-border);
  background: var(--erp-subtle);
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 600;
}
.change-ledger th.direction {
  width: 90px;
}
.change-ledger th.actorName {
  width: 10%;
}
.change-values td {
  padding: 11px 12px;
  vertical-align: top;
}
.change-values .actualEnd time {
  font-weight: 600;
}
.cell-label {
  display: none;
}
.change-ledger tbody + tbody {
  border-top: 1px solid var(--erp-border);
}
.change-notes-row > td {
  padding: 9px 12px;
  border-top: 1px dashed var(--erp-border);
  background: var(--el-fill-color-lighter);
}
.change-notes {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 26px;
  margin: 0;
}
.change-notes > div {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: baseline;
  gap: 8px;
  max-width: 100%;
}
.change-reason {
  flex: 1 1 14em;
}
.record-panel dd {
  margin: 0;
  min-width: 0;
  white-space: pre-wrap;
}
.record-files {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 14px;
}
.closure-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin: 0;
}
.closure-fields > div {
  display: grid;
  grid-template-columns: 8em minmax(0, 1fr);
  border-top: 1px solid var(--erp-border);
}
.closure-fields > div:nth-child(even):not(.full-field) {
  border-inline-start: 1px solid var(--erp-border);
}
.closure-fields dt,
.closure-fields dd {
  padding: 10px 14px;
}
.closure-fields dt {
  border-inline-end: 1px solid var(--erp-border);
  background: var(--erp-subtle);
  color: var(--erp-muted);
  font-size: 12px;
}
.full-field {
  grid-column: 1 / -1;
}
@container (max-width: 880px) {
  .change-ledger,
  .change-ledger tbody,
  .change-notes-row,
  .change-notes-row > td {
    display: block;
  }
  .change-ledger thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
  .change-ledger {
    border-top: 1px solid var(--erp-border);
  }
  .change-values {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 10px 16px;
    padding: 12px 16px;
  }
  .change-values td {
    display: grid;
    align-content: start;
    justify-items: start;
    gap: 3px;
    min-width: 0;
    padding: 0;
  }
  .cell-label {
    display: block;
  }
}
@container (max-width: 600px) {
  .change-values {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .closure-fields {
    grid-template-columns: minmax(0, 1fr);
  }
  .closure-fields > div:nth-child(even):not(.full-field) {
    border-inline-start: 0;
  }
  .closure-summary .record-impact {
    order: 1;
    flex-basis: 100%;
  }
}
@container (max-width: 440px) {
  .record-bar,
  .change-values {
    padding-inline: 12px;
  }
  .change-values,
  .change-notes {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 8px;
  }
  .change-values td,
  .change-notes > div {
    grid-template-columns: 6em minmax(0, 1fr);
    align-items: baseline;
    gap: 8px;
  }
  .closure-fields > div {
    grid-template-columns: 7.5em minmax(0, 1fr);
  }
  .closure-fields dt,
  .closure-fields dd {
    padding: 8px 10px;
  }
}
@media (max-width: 660px) {
  .policy-record-tabs :deep(.el-tabs__item) {
    padding-inline: 8px;
  }
}
</style>
