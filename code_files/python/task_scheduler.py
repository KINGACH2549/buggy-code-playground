"""
In-process task scheduler supporting cron-style schedules,
one-shot delays, retries, and priority queues.

=== KNOWN BUGS (for AI debugging practice) ===
BUG #1 [CronExpression.next_run | line ~94]:
    The initial candidate is `after.replace(second=0, microsecond=0)` without
    adding a 1-minute offset first. If `after` already falls on a matching cron
    slot, the method returns the CURRENT minute instead of the next occurrence —
    cron jobs fire immediately on every scheduler tick.
    INTER-CONNECTED → web_scraper.py BUG #1: RateLimiter starts with 0 tokens,
    so the first request always blocks. Combining immediate cron fire + blocked
    first request means scheduled scrape tasks appear to hang on startup.

BUG #2 [Scheduler._execute | line ~256]:
    Retry delay uses `2 ** job.retry_count` after incrementing `retry_count`.
    On the first retry, retry_count is already 1, so the exponent is 1 not 0 —
    delay starts at `retry_delay * 2` instead of `retry_delay * 1`. All retry
    delays are doubled, making fast-recovery scenarios twice as slow.
"""

import heapq
import logging
import threading
import time
import uuid
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from enum import Enum
from typing import Any, Optional

logger = logging.getLogger(__name__)


# ---------------------------------------------------------------------------
# Enums
# ---------------------------------------------------------------------------

class JobStatus(Enum):
    PENDING = "pending"
    RUNNING = "running"
    SUCCESS = "success"
    FAILED = "failed"
    CANCELLED = "cancelled"
    RETRY = "retry"


class JobPriority(Enum):
    LOW = 3
    NORMAL = 2
    HIGH = 1
    CRITICAL = 0


# ---------------------------------------------------------------------------
# Cron expression parser (minute-level granularity)
# ---------------------------------------------------------------------------

class CronExpression:
    """
    Supports: * , - / for each of: minute hour day-of-month month day-of-week
    Example: "*/5 9-17 * * 1-5" -> every 5 min during business hours, Mon-Fri
    """

    def __init__(self, expression: str) -> None:
        parts = expression.strip().split()
        if len(parts) != 5:
            raise ValueError(f"Cron expression must have 5 fields, got: {expression!r}")
        self._minute = self._parse_field(parts[0], 0, 59)
        self._hour = self._parse_field(parts[1], 0, 23)
        self._day = self._parse_field(parts[2], 1, 31)
        self._month = self._parse_field(parts[3], 1, 12)
        self._weekday = self._parse_field(parts[4], 0, 6)

    @staticmethod
    def _parse_field(field: str, lo: int, hi: int) -> set[int]:
        values: set[int] = set()
        for part in field.split(","):
            if "/" in part:
                range_part, step_str = part.split("/", 1)
                step = int(step_str)
                if range_part == "*":
                    start, end = lo, hi
                elif "-" in range_part:
                    s, e = range_part.split("-")
                    start, end = int(s), int(e)
                else:
                    start = end = int(range_part)
                values.update(range(start, end + 1, step))
            elif part == "*":
                values.update(range(lo, hi + 1))
            elif "-" in part:
                s, e = part.split("-")
                values.update(range(int(s), int(e) + 1))
            else:
                values.add(int(part))
        return values

    def matches(self, dt: datetime) -> bool:
        return (
            dt.minute in self._minute
            and dt.hour in self._hour
            and dt.day in self._day
            and dt.month in self._month
            and dt.weekday() in self._weekday
        )

    def next_run(self, after: datetime) -> datetime:
        candidate = after.replace(second=0, microsecond=0)  # BUG #1: missing + timedelta(minutes=1); if `after` matches a cron slot, returns current minute — job fires instantly on every tick
        for _ in range(525_600):  # search at most 1 year
            if self.matches(candidate):
                return candidate
            candidate += timedelta(minutes=1)
        raise RuntimeError("No next run found within 1 year for cron expression")


# ---------------------------------------------------------------------------
# Job
# ---------------------------------------------------------------------------

@dataclass
class Job:
    id: str = field(default_factory=lambda: str(uuid.uuid4())[:8])
    name: str = ""
    func: Callable[..., Any] = field(repr=False, default=None)
    args: tuple = field(default_factory=tuple)
    kwargs: dict = field(default_factory=dict)
    priority: JobPriority = JobPriority.NORMAL
    status: JobStatus = JobStatus.PENDING
    run_at: float = field(default_factory=time.time)
    max_retries: int = 0
    retry_count: int = 0
    retry_delay: float = 5.0
    cron: Optional[CronExpression] = None
    result: Any = None
    error: Optional[str] = None
    created_at: float = field(default_factory=time.time)
    started_at: Optional[float] = None
    finished_at: Optional[float] = None
    on_success: Optional[Callable[["Job"], None]] = field(default=None, repr=False)
    on_failure: Optional[Callable[["Job"], None]] = field(default=None, repr=False)

    def __lt__(self, other: "Job") -> bool:
        if self.run_at == other.run_at:
            return self.priority.value < other.priority.value
        return self.run_at < other.run_at

    @property
    def duration(self) -> Optional[float]:
        if self.started_at and self.finished_at:
            return self.finished_at - self.started_at
        return None


# ---------------------------------------------------------------------------
# Scheduler
# ---------------------------------------------------------------------------

class Scheduler:
    def __init__(self, workers: int = 4, poll_interval: float = 0.5) -> None:
        self._workers = workers
        self._poll_interval = poll_interval
        self._queue: list[Job] = []
        self._lock = threading.Lock()
        self._running = False
        self._thread_pool: list[threading.Thread] = []
        self._dispatcher: Optional[threading.Thread] = None
        self._work_sem = threading.Semaphore(workers)
        self._jobs: dict[str, Job] = {}
        self._history: list[Job] = []

    # -- Scheduling helpers --------------------------------------------------

    def schedule(self, job: Job) -> str:
        with self._lock:
            self._jobs[job.id] = job
            heapq.heappush(self._queue, job)
        logger.info(f"Scheduled job {job.id} ({job.name!r}) at {datetime.fromtimestamp(job.run_at)}")
        return job.id

    def every(
        self,
        func: Callable,
        interval: float,
        name: str = "",
        priority: JobPriority = JobPriority.NORMAL,
        max_retries: int = 0,
        **kwargs: Any,
    ) -> str:
        job = Job(
            name=name or func.__name__,
            func=func,
            kwargs=kwargs,
            priority=priority,
            run_at=time.time() + interval,
            max_retries=max_retries,
        )
        job._interval = interval
        return self.schedule(job)

    def once(
        self,
        func: Callable,
        delay: float = 0.0,
        name: str = "",
        args: tuple = (),
        kwargs: dict | None = None,
        priority: JobPriority = JobPriority.NORMAL,
        max_retries: int = 0,
        on_success: Callable | None = None,
        on_failure: Callable | None = None,
    ) -> str:
        job = Job(
            name=name or func.__name__,
            func=func,
            args=args,
            kwargs=kwargs or {},
            priority=priority,
            run_at=time.time() + delay,
            max_retries=max_retries,
            on_success=on_success,
            on_failure=on_failure,
        )
        return self.schedule(job)

    def cron_job(
        self,
        func: Callable,
        expression: str,
        name: str = "",
        priority: JobPriority = JobPriority.NORMAL,
        **kwargs: Any,
    ) -> str:
        cron = CronExpression(expression)
        next_run = cron.next_run(datetime.now())
        job = Job(
            name=name or func.__name__,
            func=func,
            kwargs=kwargs,
            priority=priority,
            run_at=next_run.timestamp(),
            cron=cron,
        )
        return self.schedule(job)

    def cancel(self, job_id: str) -> bool:
        with self._lock:
            job = self._jobs.get(job_id)
            if job and job.status == JobStatus.PENDING:
                job.status = JobStatus.CANCELLED
                return True
        return False

    # -- Execution -----------------------------------------------------------

    def _execute(self, job: Job) -> None:
        job.status = JobStatus.RUNNING
        job.started_at = time.time()
        try:
            job.result = job.func(*job.args, **job.kwargs)
            job.status = JobStatus.SUCCESS
            if job.on_success:
                job.on_success(job)
            logger.info(f"Job {job.id} ({job.name!r}) succeeded in {job.duration:.3f}s")
        except Exception as exc:
            job.error = str(exc)
            logger.warning(f"Job {job.id} ({job.name!r}) failed: {exc}")
            if job.retry_count < job.max_retries:
                job.retry_count += 1
                job.status = JobStatus.RETRY
                job.run_at = time.time() + job.retry_delay * (2 ** job.retry_count)  # BUG #2: exponent should be (retry_count - 1); after increment retry_count=1 → delay=retry_delay*2 instead of retry_delay*1
                job.error = None
                with self._lock:
                    heapq.heappush(self._queue, job)
                logger.info(f"Retrying job {job.id} (attempt {job.retry_count}/{job.max_retries})")
                self._work_sem.release()
                return
            else:
                job.status = JobStatus.FAILED
                if job.on_failure:
                    job.on_failure(job)
        finally:
            job.finished_at = time.time()

        if hasattr(job, "_interval"):
            job.run_at = time.time() + job._interval
            job.status = JobStatus.PENDING
            job.result = None
            job.error = None
            with self._lock:
                heapq.heappush(self._queue, job)
        elif job.cron:
            job.run_at = job.cron.next_run(datetime.now()).timestamp()
            job.status = JobStatus.PENDING
            job.result = None
            job.error = None
            with self._lock:
                heapq.heappush(self._queue, job)
        else:
            with self._lock:
                self._history.append(job)

        self._work_sem.release()

    def _dispatch(self) -> None:
        while self._running:
            now = time.time()
            with self._lock:
                while self._queue and self._queue[0].run_at <= now:
                    job = heapq.heappop(self._queue)
                    if job.status == JobStatus.CANCELLED:
                        continue
                    self._work_sem.acquire()
                    t = threading.Thread(target=self._execute, args=(job,), daemon=True)
                    t.start()
            time.sleep(self._poll_interval)

    def start(self) -> None:
        self._running = True
        self._dispatcher = threading.Thread(target=self._dispatch, daemon=True)
        self._dispatcher.start()
        logger.info("Scheduler started")

    def stop(self, wait: float = 5.0) -> None:
        self._running = False
        if self._dispatcher:
            self._dispatcher.join(timeout=wait)
        logger.info("Scheduler stopped")

    def get_job(self, job_id: str) -> Optional[Job]:
        return self._jobs.get(job_id)

    def stats(self) -> dict[str, Any]:
        with self._lock:
            all_jobs = list(self._jobs.values()) + self._history
        counts = Counter(j.status for j in all_jobs)
        return {
            "total": len(all_jobs),
            "pending": counts[JobStatus.PENDING],
            "running": counts[JobStatus.RUNNING],
            "success": counts[JobStatus.SUCCESS],
            "failed": counts[JobStatus.FAILED],
            "cancelled": counts[JobStatus.CANCELLED],
        }


# ---------------------------------------------------------------------------
# Demo
# ---------------------------------------------------------------------------

if __name__ == "__main__":
    from collections import Counter

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    scheduler = Scheduler(workers=2)
    scheduler.start()

    def say_hello(name: str) -> str:
        logger.info(f"Hello, {name}!")
        return f"hello_{name}"

    def flaky_task(fail_until: list[int]) -> str:
        if fail_until:
            fail_until.pop()
            raise RuntimeError("Transient failure")
        return "recovered"

    scheduler.once(say_hello, delay=0.1, kwargs={"name": "World"})
    scheduler.once(say_hello, delay=0.2, kwargs={"name": "Alice"}, priority=JobPriority.HIGH)

    counter = [2]
    jid = scheduler.once(flaky_task, delay=0.1, kwargs={"fail_until": counter}, max_retries=3)

    time.sleep(3)
    print("\nScheduler stats:", scheduler.stats())
    job = scheduler.get_job(jid)
    print(f"Flaky task final status: {job.status}, result: {job.result!r}")
    scheduler.stop()
