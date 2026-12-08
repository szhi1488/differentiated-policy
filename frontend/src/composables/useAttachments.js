import { computed, ref } from 'vue'
import { createRequestId } from '../utils/request-id'
import { deleteAttachment, uploadAttachment } from '../api/attachments'
import {
  ATTACHMENT_ACCEPT,
  ATTACHMENT_MAX_COUNT,
  ATTACHMENT_MAX_SIZE,
} from '../constants/attachments'

/** 上传成功后保留服务端标识；失败保留原文件供用户手动重试。 */
export function useAttachments({
  onChange = () => {},
  canEdit = () => true,
  discardUnboundOnRestore = false,
} = {}) {
  const files = ref([])
  const attachmentNotice = ref('')
  const attachmentsBusy = computed(() =>
    files.value.some((entry) => ['uploading', 'deleting'].includes(entry.status)),
  )
  const attachmentsFailed = computed(() => files.value.some((entry) => entry.status === 'failed'))
  let revision = 0
  let operation

  function changed() {
    onChange(
      files.value
        .filter((entry) => entry.attachment)
        .map(({ attachment }) => ({
          type: 'FILE',
          id: attachment.id,
          originalName: attachment.originalName,
        })),
    )
  }

  function boundFile(attachment) {
    return {
      id: attachment.id,
      file: null,
      attachment: { ...attachment },
      status: 'uploaded',
      bound: true,
      error: '',
    }
  }

  function restore(attachments = []) {
    revision++
    operation?.abort()
    if (discardUnboundOnRestore) {
      const kept = new Set(attachments.map((item) => item.id))
      const removed = files.value.filter(
        (file) => file.attachment && !file.bound && !kept.has(file.attachment.id),
      )
      // 草稿或历史轮次已绑定的文件由服务端保护，清理不影响下一份表单。
      void Promise.allSettled(removed.map((file) => deleteAttachment(file.attachment.id)))
    }
    files.value = attachments.map(boundFile)
    attachmentNotice.value = ''
  }

  function markBound(saved) {
    const boundIds = saved && new Set(saved.map((item) => item.id))
    for (const entry of files.value) {
      if (entry.attachment) {
        entry.bound = !boundIds || boundIds.has(entry.attachment.id)
      }
    }
  }

  function reconcile(visible, saved) {
    const current = new Map(
      files.value.filter((entry) => entry.attachment).map((entry) => [entry.attachment.id, entry]),
    )
    files.value = [
      ...visible.map((item) => current.get(item.id) ?? boundFile(item)),
      ...files.value.filter((entry) => !entry.attachment),
    ]
    markBound(saved)
  }

  async function upload(entry) {
    const current = revision
    const controller = new AbortController()
    operation = controller
    entry.status = 'uploading'
    entry.error = ''
    try {
      const attachment = await uploadAttachment(entry.file, controller.signal)
      if (current !== revision) {
        return
      }
      entry.attachment = attachment
      entry.status = 'uploaded'
      changed()
    } catch (error) {
      if (current !== revision) {
        return
      }
      entry.status = 'failed'
      entry.error = error.message
    }
  }

  async function addFiles(list) {
    if (!canEdit() || attachmentsBusy.value) {
      return
    }
    attachmentNotice.value = ''
    const selected = Array.from(list || [])
    if (files.value.length + selected.length > ATTACHMENT_MAX_COUNT) {
      attachmentNotice.value = `当前页面最多添加 ${ATTACHMENT_MAX_COUNT} 个附件。`
      return
    }
    const ids = []
    for (const file of selected) {
      const extension = file.name.slice(file.name.lastIndexOf('.')).toLowerCase()
      if (!ATTACHMENT_ACCEPT.split(',').includes(extension) || !file.size) {
        attachmentNotice.value = '请选择非空的 PDF、Word、Excel、PNG 或 JPG 文件。'
        continue
      }
      if (file.size > ATTACHMENT_MAX_SIZE) {
        attachmentNotice.value = '单个附件不能超过 20MB。'
        continue
      }
      const id = createRequestId()
      ids.push(id)
      files.value.push({ id, file, attachment: null, status: 'uploading', error: '' })
    }
    // 逐个上传，避免多个大文件同时占用连接和内存。
    const current = revision
    for (const id of ids) {
      if (current !== revision) {
        return
      }
      await upload(files.value.find((entry) => entry.id === id))
    }
  }

  async function retryFile(entry) {
    if (!canEdit() || attachmentsBusy.value || entry.status !== 'failed') {
      return
    }
    await upload(entry)
  }

  async function removeFile(entry) {
    if (!canEdit() || attachmentsBusy.value) {
      return false
    }
    const current = revision
    if (entry.attachment && !entry.bound) {
      entry.status = 'deleting'
      entry.error = ''
      try {
        await deleteAttachment(entry.attachment.id)
      } catch (error) {
        if (current !== revision) {
          return false
        }
        if (error.status !== 404 && error.code !== 'ATTACHMENT_REFERENCED') {
          entry.status = 'uploaded'
          entry.error = error.message
          return false
        }
      }
    }
    if (current !== revision) {
      return false
    }
    files.value = files.value.filter((item) => item.id !== entry.id)
    changed()
    return true
  }

  async function clearFiles() {
    if (attachmentsBusy.value) {
      return false
    }
    for (const entry of [...files.value]) {
      if (!(await removeFile(entry))) {
        return false
      }
    }
    attachmentNotice.value = ''
    return true
  }

  return {
    files,
    attachmentsFailed,
    restore,
    markBound,
    reconcile,
    attachmentNotice,
    attachmentsBusy,
    addFiles,
    retryFile,
    removeFile,
    clearFiles,
  }
}
