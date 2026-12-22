/** Poll a view while visible. A slow request cannot overlap its next tick or restart a disposed timer. */
export function visiblePoll(load: () => Promise<void>, delay: number | (() => number)): () => void {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let stopped = false;
  let loading = false;
  let refreshOnReturn = false;

  async function run() {
    if (stopped || document.hidden) return;
    if (loading) {
      refreshOnReturn = true;
      return;
    }
    loading = true;
    try {
      await load();
    } finally {
      loading = false;
      if (!stopped && !document.hidden) {
        const ms = typeof delay === 'function' ? delay() : delay;
        timer = setTimeout(run, refreshOnReturn ? 0 : ms);
      }
      refreshOnReturn = false;
    }
  }

  function visibilityChanged() {
    clearTimeout(timer);
    if (!document.hidden) void run();
  }
  document.addEventListener('visibilitychange', visibilityChanged);
  void run();
  return () => {
    stopped = true;
    clearTimeout(timer);
    document.removeEventListener('visibilitychange', visibilityChanged);
  };
}
