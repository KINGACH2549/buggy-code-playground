/**
 * Full-featured CLI Todo application.
 * Features: CRUD, priorities, due dates, tags, filtering, sorting,
 * persistence (JSON file), and colorized terminal output.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [TodoStore.#load | ~line 114]:
 *   `Math.max(...this.#todos.map(t => t.id))` is called without the fallback 0.
 *   When the persisted file has todos but the parsed array happens to be empty
 *   (parse error recovery), `Math.max()` with no arguments returns -Infinity.
 *   `nextId` becomes -Infinity + 1 = -Infinity, and every new todo gets
 *   id -Infinity, making all `find(id)` lookups fail.
 *   INTER-CONNECTED → state_manager.js BUG #1: createReducer proxies original
 *   state directly; combined with -Infinity ids, filtering `state.todos.items`
 *   by id never matches and the UI appears empty even after adding todos.
 *
 * BUG #2 [Todo.isOverdue getter | ~line 60]:
 *   Comparison uses `>` instead of `<`. A todo is reported overdue when its due
 *   date is IN THE FUTURE, and not-overdue when it is past. All overdue
 *   highlighting and filters are inverted.
 */

const fs = require('fs');
const path = require('path');
const readline = require('readline');

// -----------------------------------------------------------------------
// ANSI colors
// -----------------------------------------------------------------------

const C = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  dim: '\x1b[2m',
  red: '\x1b[31m',
  green: '\x1b[32m',
  yellow: '\x1b[33m',
  blue: '\x1b[34m',
  magenta: '\x1b[35m',
  cyan: '\x1b[36m',
  white: '\x1b[37m',
  bgRed: '\x1b[41m',
};

const colorize = (text, ...codes) => `${codes.join('')}${text}${C.reset}`;

// -----------------------------------------------------------------------
// Todo model
// -----------------------------------------------------------------------

const Priority = { LOW: 1, MEDIUM: 2, HIGH: 3, CRITICAL: 4 };
const PriorityLabel = { 1: 'Low', 2: 'Medium', 3: 'High', 4: 'Critical' };
const PriorityColor = {
  1: C.dim,
  2: C.white,
  3: C.yellow,
  4: C.red + C.bold,
};

class Todo {
  constructor({ id, text, done = false, priority = Priority.MEDIUM, tags = [],
    dueDate = null, createdAt = new Date().toISOString(), notes = '' }) {
    this.id = id;
    this.text = text;
    this.done = done;
    this.priority = priority;
    this.tags = tags;
    this.dueDate = dueDate;
    this.createdAt = createdAt;
    this.completedAt = null;
    this.notes = notes;
  }

  get isOverdue() {
    if (!this.dueDate || this.done) return false;
    return new Date(this.dueDate) > new Date(); // BUG #2: should be <; future dates are flagged overdue, past dates are not — all overdue logic is inverted
  }

  get dueDateFormatted() {
    if (!this.dueDate) return '-';
    const d = new Date(this.dueDate);
    return d.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' });
  }

  complete() {
    this.done = true;
    this.completedAt = new Date().toISOString();
  }

  toJSON() {
    return {
      id: this.id,
      text: this.text,
      done: this.done,
      priority: this.priority,
      tags: this.tags,
      dueDate: this.dueDate,
      createdAt: this.createdAt,
      completedAt: this.completedAt,
      notes: this.notes,
    };
  }

  static fromJSON(data) {
    const todo = new Todo(data);
    todo.completedAt = data.completedAt ?? null;
    return todo;
  }
}

// -----------------------------------------------------------------------
// TodoStore
// -----------------------------------------------------------------------

class TodoStore {
  #todos = [];
  #nextId = 1;
  #filePath;

  constructor(filePath = './todos.json') {
    this.#filePath = filePath;
    this.#load();
  }

  #load() {
    if (!fs.existsSync(this.#filePath)) return;
    try {
      const raw = JSON.parse(fs.readFileSync(this.#filePath, 'utf-8'));
      this.#todos = raw.todos.map(Todo.fromJSON);
      this.#nextId = raw.nextId ?? (Math.max(...this.#todos.map((t) => t.id)) + 1); // BUG #1: missing fallback 0; Math.max() with no args returns -Infinity → nextId = -Infinity for empty arrays
    } catch (e) {
      console.warn('Could not load todos:', e.message);
    }
  }

  save() {
    fs.writeFileSync(
      this.#filePath,
      JSON.stringify({ todos: this.#todos.map((t) => t.toJSON()), nextId: this.#nextId }, null, 2),
      'utf-8'
    );
  }

  add({ text, priority = Priority.MEDIUM, tags = [], dueDate = null, notes = '' }) {
    const todo = new Todo({ id: this.#nextId++, text, priority, tags, dueDate, notes });
    this.#todos.push(todo);
    this.save();
    return todo;
  }

  get(id) { return this.#todos.find((t) => t.id === id); }

  update(id, updates) {
    const todo = this.get(id);
    if (!todo) throw new Error(`Todo #${id} not found`);
    Object.assign(todo, updates);
    this.save();
    return todo;
  }

  complete(id) {
    const todo = this.get(id);
    if (!todo) throw new Error(`Todo #${id} not found`);
    todo.complete();
    this.save();
    return todo;
  }

  delete(id) {
    const idx = this.#todos.findIndex((t) => t.id === id);
    if (idx === -1) throw new Error(`Todo #${id} not found`);
    const [removed] = this.#todos.splice(idx, 1);
    this.save();
    return removed;
  }

  clearCompleted() {
    const before = this.#todos.length;
    this.#todos = this.#todos.filter((t) => !t.done);
    this.save();
    return before - this.#todos.length;
  }

  filter({ done, priority, tags, overdue, search } = {}) {
    return this.#todos.filter((t) => {
      if (done !== undefined && t.done !== done) return false;
      if (priority !== undefined && t.priority !== priority) return false;
      if (tags?.length && !tags.some((tag) => t.tags.includes(tag))) return false;
      if (overdue && !t.isOverdue) return false;
      if (search && !t.text.toLowerCase().includes(search.toLowerCase())) return false;
      return true;
    });
  }

  sort(todos, by = 'priority', desc = true) {
    const comparators = {
      id: (a, b) => a.id - b.id,
      priority: (a, b) => a.priority - b.priority,
      due: (a, b) => {
        if (!a.dueDate && !b.dueDate) return 0;
        if (!a.dueDate) return 1;
        if (!b.dueDate) return -1;
        return new Date(a.dueDate) - new Date(b.dueDate);
      },
      created: (a, b) => new Date(a.createdAt) - new Date(b.createdAt),
      text: (a, b) => a.text.localeCompare(b.text),
    };
    const cmp = comparators[by] ?? comparators.priority;
    return [...todos].sort((a, b) => desc ? cmp(b, a) : cmp(a, b));
  }

  stats() {
    const total = this.#todos.length;
    const done = this.#todos.filter((t) => t.done).length;
    const overdue = this.#todos.filter((t) => t.isOverdue).length;
    const byPriority = Object.fromEntries(
      Object.entries(Priority).map(([label, val]) => [
        label,
        this.#todos.filter((t) => t.priority === val && !t.done).length,
      ])
    );
    return { total, done, pending: total - done, overdue, byPriority };
  }

  all() { return [...this.#todos]; }
}

// -----------------------------------------------------------------------
// Renderer
// -----------------------------------------------------------------------

class Renderer {
  static renderTodo(todo, index) {
    const check = todo.done ? colorize('✓', C.green, C.bold) : colorize('○', C.dim);
    const priority = colorize(PriorityLabel[todo.priority], PriorityColor[todo.priority]);
    const text = todo.done ? colorize(todo.text, C.dim) : todo.text;
    const tags = todo.tags.length ? colorize(`[${todo.tags.join(', ')}]`, C.cyan) : '';
    const due = todo.dueDate
      ? (todo.isOverdue
          ? colorize(`due:${todo.dueDateFormatted}`, C.bgRed)
          : colorize(`due:${todo.dueDateFormatted}`, C.magenta))
      : '';
    return `  ${String(todo.id).padStart(3)}  ${check}  ${String(index + 1).padStart(2)}.  ${text} ${tags} ${due}  ${colorize(`(${priority})`, C.dim)}`;
  }

  static renderList(todos, title = 'Todos') {
    if (todos.length === 0) {
      console.log(colorize('  (no todos)', C.dim));
      return;
    }
    console.log(colorize(`\n  ${title} (${todos.length})`, C.bold));
    console.log(colorize('  ' + '─'.repeat(70), C.dim));
    todos.forEach((t, i) => console.log(this.renderTodo(t, i)));
  }

  static renderStats(stats) {
    console.log(colorize('\n  Stats', C.bold));
    console.log(colorize('  ' + '─'.repeat(40), C.dim));
    console.log(`  Total   : ${stats.total}`);
    console.log(`  Done    : ${colorize(stats.done, C.green)}`);
    console.log(`  Pending : ${colorize(stats.pending, C.yellow)}`);
    console.log(`  Overdue : ${colorize(stats.overdue, C.red)}`);
    console.log('  By priority (pending):');
    for (const [label, count] of Object.entries(stats.byPriority)) {
      if (count > 0) console.log(`    ${label.padEnd(10)}: ${count}`);
    }
  }
}

// -----------------------------------------------------------------------
// Demo
// -----------------------------------------------------------------------

function runDemo() {
  const store = new TodoStore('/tmp/demo_todos.json');

  store.add({ text: 'Fix critical bug in production', priority: Priority.CRITICAL, tags: ['work', 'bug'], dueDate: new Date(Date.now() - 86400000).toISOString() });
  store.add({ text: 'Write unit tests for auth module', priority: Priority.HIGH, tags: ['work', 'testing'] });
  store.add({ text: 'Review pull request #42', priority: Priority.MEDIUM, tags: ['work'] });
  store.add({ text: 'Buy groceries', priority: Priority.LOW, tags: ['personal'], dueDate: new Date(Date.now() + 86400000 * 2).toISOString() });
  store.add({ text: 'Read "Clean Code" chapter 5', priority: Priority.LOW, tags: ['learning'] });
  store.add({ text: 'Deploy feature to staging', priority: Priority.HIGH, tags: ['work', 'devops'] });

  store.complete(3);

  const all = store.sort(store.all(), 'priority', true);
  Renderer.renderList(all, 'All Todos');

  const pending = store.sort(store.filter({ done: false }), 'priority', true);
  Renderer.renderList(pending, 'Pending (sorted by priority)');

  const overdue = store.filter({ overdue: true });
  Renderer.renderList(overdue, 'Overdue');

  Renderer.renderStats(store.stats());

  const cleared = store.clearCompleted();
  console.log(colorize(`\n  Cleared ${cleared} completed todo(s)`, C.green));
}

runDemo();
