import { onMounted, onScopeDispose, watch } from 'vue'
import { readPolicyReviewRound } from '../api/policy-reviews'
import { useLatestQuery } from './useLatestQuery'
import { useSubsidyUpdates } from './useSubsidyUpdates'

export function usePolicyReviewRound(props) {
  const query = useLatestQuery()
  function load(keepData = false) {
    return query.run(
      (signal) => readPolicyReviewRound(props.policyId, props.submissionVersion, signal),
      { keepData },
    )
  }
  const refresh = () => load()
  function refreshOnReturn() {
    if (!document.hidden && !query.loading.value) {
      void load(Boolean(query.data.value))
    }
  }
  watch([() => props.policyId, () => props.submissionVersion], refresh, { immediate: true })
  useSubsidyUpdates(refreshOnReturn)
  onMounted(() => {
    window.addEventListener('focus', refreshOnReturn)
    document.addEventListener('visibilitychange', refreshOnReturn)
  })
  onScopeDispose(() => {
    window.removeEventListener('focus', refreshOnReturn)
    document.removeEventListener('visibilitychange', refreshOnReturn)
  })
  return { round: query.data, loading: query.loading, error: query.error, refresh }
}
