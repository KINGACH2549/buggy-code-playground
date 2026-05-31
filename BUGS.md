# Bug Index — Code Reader Tool

All bugs are intentionally planted for AI debugging practice.
Each file contains a `=== KNOWN BUGS ===` block at the top with full descriptions.
Inline comments mark every bug site with `// BUG [N]:` or `# BUG [N]:`.

---

## Inter-connected Bug Groups

Fixing one side of a group without fixing the other leaves the system broken.

### Group 1 — Python: `data_structures.py` ↔ `ml_pipeline.py`
| File | Bug | Effect |
|---|---|---|
| `data_structures.py` | `MinHeap._sift_down` uses `>` instead of `<` | Heap behaves as MaxHeap; priority queues return wrong order |
| `data_structures.py` | `LinkedList.reverse` assigns `cur` (None) to `_head` | Reversal clears the list |
| `ml_pipeline.py` | `StandardScaler.fit` divides variance by `len-1` | ZeroDivisionError for single-sample groups; wrong scaling |
| `ml_pipeline.py` | `cross_validate` train slice includes validation fold | Data leakage — reported accuracy is inflated |

**Connection:** Wrong heap ordering corrupts any pipeline step relying on priority; wrong scaling feeds mis-scaled features into a wrongly-prioritised pipeline.

---

### Group 2 — Python: `database_manager.py` ↔ `rest_client.py`
| File | Bug | Effect |
|---|---|---|
| `database_manager.py` | `QueryBuilder.build` — OFFSET before LIMIT | SQLite `OperationalError` for paginated queries |
| `database_manager.py` | `DatabaseManager.delete` wraps params in extra tuple | Wrong binding type; DELETE always fails |
| `rest_client.py` | `LRUCache.put` — eviction never removes key from `_order` | `_order` grows unboundedly; stale keys block valid cache entries |
| `rest_client.py` | `RestClient._build_chain` iterates forward instead of `reversed` | Middleware layers applied inside-out; retry wraps logging |

**Connection:** Paginated DB-backed API responses are cached with wrong SQL results AND a broken LRU cache — fixing only one side means either wrong data is returned, or it's returned in the wrong order.

---

### Group 3 — Python: `task_scheduler.py` ↔ `web_scraper.py`
| File | Bug | Effect |
|---|---|---|
| `task_scheduler.py` | `CronExpression.next_run` misses `+ timedelta(minutes=1)` | Cron jobs fire immediately on every scheduler tick |
| `task_scheduler.py` | `Scheduler._execute` retry exponent uses post-increment count | All retry delays are doubled |
| `web_scraper.py` | `RateLimiter.__init__` starts `_tokens = 0` instead of capacity | First scrape request always blocks |
| `web_scraper.py` | `PageParser.handle_starttag` — `href = dict(attrs).get("href")` | `None` href crashes `urljoin` with TypeError |

**Connection:** Cron fires immediately → hits the rate limiter → first request blocks because tokens start at 0 → appears to hang. Both must be fixed for scheduled scraping to start cleanly.

---

### Group 4 — Java: `BankingSystem.java` ↔ `InventoryManager.java`
| File | Bug | Effect |
|---|---|---|
| `BankingSystem.java` | `Account.withdraw` decrements balance before `validateWithdrawal` | Valid withdrawals rejected; check runs on already-reduced balance |
| `InventoryManager.java` | `Inventory.sell` decrements quantity before the stock check | Stock goes negative; `IllegalStateException` never thrown |
| `InventoryManager.java` | `PurchaseOrder.totalCost` uses `getUnitPrice()` not `getCostPrice()` | PO cost over-reported by retail margin |

**Connection:** Both implement the same "mutate-then-validate" anti-pattern. Code review or tests written after fixing one will catch the same pattern in the other.

---

### Group 5 — Java: `StudentManagement.java` ↔ `GraphAlgorithms.java`
| File | Bug | Effect |
|---|---|---|
| `StudentManagement.java` | `Enrollment.getGradePoints` missing `* course.getCredits()` | Unweighted GPA — 1-credit course counts same as 4-credit |
| `StudentManagement.java` | `Department.getTopStudents` missing `.reversed()` | Returns worst students as "top" students |
| `GraphAlgorithms.java` | `dijkstra` uses `int nd` — integer overflow on MAX_VALUE | All shortest paths corrupted when graph has unreachable nodes |
| `GraphAlgorithms.java` | `bellmanFord` initialises `dist[source] = 1` not 0 | All distances off by 1; source self-distance = 1 |

**Connection:** If course-prerequisite graphs use Bellman-Ford to find critical paths and those distances drive credit-weighting logic in GPA calculations, both bugs compound — paths are wrong AND weights are wrong.

---

### Group 6 — Java: `DesignPatterns.java` ↔ `GraphAlgorithms.java`
| File | Bug | Effect |
|---|---|---|
| `DesignPatterns.java` | `BubbleSort` inner loop `j < n - i` not `n - i - 1` | `IndexOutOfBoundsException` on first pass |
| `DesignPatterns.java` | `TextEditor.deleteRange.undo` inserts at `end` not `start` | Buffer corrupted on undo |

**Connection:** Sorting graph node results via BubbleSort crashes before the Dijkstra overflow can be observed — both must be fixed to run the combined demo.

---

### Group 7 — Java: `FileProcessor.java` ↔ `StudentManagement.java`
| File | Bug | Effect |
|---|---|---|
| `FileProcessor.java` | `parseCSV` data rows use `split(",")` without `-1` | Trailing empty CSV fields silently dropped |
| `FileProcessor.java` | `unzip` path traversal check uses un-normalized `targetDir` | Zip-slip vulnerability — crafted entries can escape target dir |

**Connection:** If student data is loaded from CSV files, dropped trailing fields (e.g. empty notes column) misalign column mapping AND the unweighted GPA bug makes the misaligned credit values wrong twice over.

---

### Group 8 — JavaScript: `state_manager.js` ↔ `todo_app.js`
| File | Bug | Effect |
|---|---|---|
| `state_manager.js` | `createReducer` Proxy proxies original state (no copy) | Mutations to nested objects bypass change detection; state not updated |
| `state_manager.js` | `applyMiddleware` uses `reduce` not `reduceRight` | Middleware order inverted; logger runs innermost, retry outermost |
| `todo_app.js` | `TodoStore.#load` — `Math.max()` with no args = -Infinity | All new todos get id -Infinity; find/update/delete all fail |
| `todo_app.js` | `Todo.isOverdue` uses `>` not `<` | Future todos flagged overdue; past todos shown as fine |

**Connection:** State mutations to `todos.items` array (a nested object) are silently dropped AND new todos have invalid ids — UI always appears empty.

---

### Group 9 — JavaScript: `event_emitter.js` ↔ `state_manager.js`
| File | Bug | Effect |
|---|---|---|
| `event_emitter.js` | Wildcard `#runListeners` passes `args` not `[event, ...args]` | Wildcard listeners never receive the event name |
| `event_emitter.js` | `waitFor` resolves `args[0]` not `args` | Multi-argument events lose all but first arg in async wait |

**Connection:** If the store publishes state-change events via EventEmitter, wildcard subscribers receive garbled arguments AND the middleware runs in wrong order — debugging either one in isolation appears to fix the symptom but not the root cause.

---

### Group 10 — JavaScript: `data_validator.js` ↔ `http_client.js`
| File | Bug | Effect |
|---|---|---|
| `data_validator.js` | `NumberValidator` accepts `null`/`false`/`""` as 0 | Silent coercion corrupts numeric configs |
| `data_validator.js` | `ObjectValidator.extend` drops `strict` flag | Extended schemas accept unknown keys silently |
| `http_client.js` | `LRUCache.set` eviction skips expiry check | Expired entries can block new cache writes |
| `http_client.js` | Response interceptor result discarded (`await fulfilled(resp)`) | All response transformations silently lost |

**Connection:** Null timeout configs coerce to 0 → requests hang indefinitely (0 = no timeout guard) → expired cache entries accumulate → response interceptors that would handle timeouts cannot run because their return values are discarded.

---

### Group 11 — JavaScript: `data_validator.js` ↔ `algorithms.js`
| File | Bug | Effect |
|---|---|---|
| `algorithms.js` | `coinChange` uses `c < i` not `c <= i` | Exact-denomination coins skipped; returns -1 for solvable amounts |
| `algorithms.js` | `binarySearch` uses `lo < hi` not `lo <= hi` | Target at last position always returns -1 |

**Connection:** If coin denominations come from a validated config where null becomes 0, `coinChange` enters an infinite loop (0-denomination); if `binarySearch` is used to locate coin values in a sorted denomination list, the last valid denomination is always missed — two bugs that must both be addressed for correct dynamic programming on validated inputs.

---

## Quick Reference: All Bug Locations

| File | Bug | Line (approx) |
|---|---|---|
| `python/data_structures.py` | MinHeap _sift_down comparisons flipped | ~295 |
| `python/data_structures.py` | LinkedList.reverse assigns None to _head | ~148 |
| `python/ml_pipeline.py` | StandardScaler variance divides by len-1 | ~55 |
| `python/ml_pipeline.py` | cross_validate train includes validation fold | ~275 |
| `python/database_manager.py` | OFFSET before LIMIT in QueryBuilder | ~103 |
| `python/database_manager.py` | delete wraps params in extra tuple | ~212 |
| `python/rest_client.py` | LRUCache.put eviction skips _order.pop | ~195 |
| `python/rest_client.py` | _build_chain iterates forward not reversed | ~292 |
| `python/task_scheduler.py` | CronExpression.next_run no +1 minute | ~112 |
| `python/task_scheduler.py` | retry delay exponent off by 1 | ~274 |
| `python/web_scraper.py` | RateLimiter._tokens starts at 0 | ~118 |
| `python/web_scraper.py` | href default removed, crashes on None | ~102 |
| `java/BankingSystem.java` | withdraw mutates before validates | ~93 |
| `java/InventoryManager.java` | sell mutates before validates | ~233 |
| `java/InventoryManager.java` | PurchaseOrder.totalCost uses unit price | ~157 |
| `java/StudentManagement.java` | getGradePoints missing * credits | ~114 |
| `java/StudentManagement.java` | getTopStudents ascending order | ~253 |
| `java/GraphAlgorithms.java` | dijkstra int overflow on nd | ~168 |
| `java/GraphAlgorithms.java` | bellmanFord dist[source] = 1 | ~187 |
| `java/DesignPatterns.java` | BubbleSort inner loop n-i not n-i-1 | ~181 |
| `java/DesignPatterns.java` | TextEditor.deleteRange undo inserts at end | ~304 |
| `java/FileProcessor.java` | parseCSV split without -1 limit | ~182 |
| `java/FileProcessor.java` | unzip targetDir not normalized | ~248 |
| `javascript/state_manager.js` | createReducer proxies original state | ~55 |
| `javascript/state_manager.js` | applyMiddleware uses reduce not reduceRight | ~89 |
| `javascript/event_emitter.js` | wildcard passes wrong args | ~54 |
| `javascript/event_emitter.js` | waitFor resolves first arg only | ~112 |
| `javascript/data_validator.js` | NumberValidator accepts null as 0 | ~158 |
| `javascript/data_validator.js` | ObjectValidator.extend drops strict | ~259 |
| `javascript/http_client.js` | LRUCache eviction skips expiry | ~73 |
| `javascript/http_client.js` | response interceptor result discarded | ~222 |
| `javascript/todo_app.js` | Math.max() empty array = -Infinity | ~131 |
| `javascript/todo_app.js` | isOverdue uses > not < | ~77 |
| `javascript/algorithms.js` | coinChange uses c < i not c <= i | ~214 |
| `javascript/algorithms.js` | binarySearch uses lo < hi not lo <= hi | ~141 |
