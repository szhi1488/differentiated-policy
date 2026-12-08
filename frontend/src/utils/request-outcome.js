/** 写请求的回执不足以确认是否已经生效，恢复方式由具体业务决定。 */
export function isWriteOutcomeUnknown(error) {
  if (error?.status >= 400) {
    return error.status >= 500
  }
  return ['network', 'timeout', 'parse'].includes(error?.kind)
}
