/**
 * Redux-like state management library.
 * Features: store, reducers, middleware, selectors, devtools logging.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [createReducer Proxy | ~line 38]:
 *   The draft Proxy does a shallow `{ ...state }` copy, so nested objects are
 *   shared by reference. Mutations to nested properties (e.g. `draft.items[0].done`)
 *   bypass the Proxy `set` trap — `changed` stays false and the reducer returns
 *   the original state, silently dropping the update.
 *   INTER-CONNECTED → todo_app.js BUG #1: TodoStore.#load uses Math.max() on an
 *   empty array returning -Infinity for nextId; combined with state not updating
 *   on nested mutations, new todos are created with id -Infinity and never appear
 *   in filtered views.
 *
 * BUG #2 [applyMiddleware | ~line 72]:
 *   Uses `reduce` (left fold) instead of `reduceRight`. Middlewares are
 *   composed in reverse order — the first middleware in the array (loggerMiddleware)
 *   ends up as the innermost wrapper, so it never fires for retried requests.
 */

// -----------------------------------------------------------------------
// Action helpers
// -----------------------------------------------------------------------

function createAction(type, preparePayload) {
  const actionCreator = preparePayload
    ? (...args) => ({ type, payload: preparePayload(...args) })
    : (payload) => ({ type, payload });
  actionCreator.type = type;
  actionCreator.toString = () => type;
  return actionCreator;
}

function createAsyncAction(type) {
  return {
    pending: createAction(`${type}/pending`),
    fulfilled: createAction(`${type}/fulfilled`),
    rejected: createAction(`${type}/rejected`),
  };
}

// -----------------------------------------------------------------------
// Reducer helpers
// -----------------------------------------------------------------------

function createReducer(initialState, handlers) {
  return function reducer(state = initialState, action) {
    const handler = handlers[action.type];
    if (!handler) return state;

    // Allow immer-style direct mutation via Proxy
    let changed = false;
    const draft = new Proxy(state, { // BUG #1: proxies original state directly (no shallow copy); mutations affect original object and `changed` may never be set for nested property writes
      set(target, key, value) {
        target[key] = value;
        changed = true;
        return true;
      },
    });
    const result = handler(draft, action);
    if (result !== undefined) return result;
    return changed ? { ...draft } : state;
  };
}

function combineReducers(reducers) {
  return function combination(state = {}, action) {
    let hasChanged = false;
    const nextState = {};
    for (const [key, reducer] of Object.entries(reducers)) {
      const prevSlice = state[key];
      const nextSlice = reducer(prevSlice, action);
      nextState[key] = nextSlice;
      hasChanged = hasChanged || nextSlice !== prevSlice;
    }
    return hasChanged ? nextState : state;
  };
}

// -----------------------------------------------------------------------
// Middleware
// -----------------------------------------------------------------------

function applyMiddleware(...middlewares) {
  return (store) => {
    const chain = middlewares.map((mw) => mw(store));
    return chain.reduce((next, mw) => mw(next), store.dispatch); // BUG #2: should be reduceRight; reduce composes middlewares in wrong order — outermost middleware runs last
  };
}

const loggerMiddleware = (store) => (next) => (action) => {
  console.group(`[Action] ${action.type}`);
  console.log('prev state:', store.getState());
  console.log('action    :', action);
  const result = next(action);
  console.log('next state:', store.getState());
  console.groupEnd();
  return result;
};

function thunkMiddleware(store) {
  return (next) => (action) => {
    if (typeof action === 'function') {
      return action(store.dispatch, store.getState);
    }
    return next(action);
  };
}

function batchMiddleware(store) {
  return (next) => (action) => {
    if (action.type === '@@BATCH') {
      action.payload.forEach((a) => next(a));
      return;
    }
    return next(action);
  };
}

const batchActions = (actions) => ({ type: '@@BATCH', payload: actions });

// -----------------------------------------------------------------------
// Store
// -----------------------------------------------------------------------

function createStore(reducer, initialState, enhancer) {
  if (typeof initialState === 'function') {
    enhancer = initialState;
    initialState = undefined;
  }

  let currentState = initialState;
  let currentReducer = reducer;
  const listeners = new Set();
  let dispatching = false;

  function getState() {
    if (dispatching) throw new Error('Cannot call getState during dispatch');
    return currentState;
  }

  function dispatch(action) {
    if (typeof action !== 'object' || action === null || !action.type) {
      throw new TypeError('Actions must be plain objects with a `type` field');
    }
    if (dispatching) throw new Error('Reducers may not dispatch actions');

    try {
      dispatching = true;
      currentState = currentReducer(currentState, action);
    } finally {
      dispatching = false;
    }

    for (const listener of listeners) listener();
    return action;
  }

  function subscribe(listener) {
    if (typeof listener !== 'function') throw new TypeError('Listener must be a function');
    listeners.add(listener);
    return () => listeners.delete(listener);
  }

  function replaceReducer(nextReducer) {
    currentReducer = nextReducer;
    dispatch({ type: '@@INIT/REPLACE' });
  }

  dispatch({ type: '@@INIT' });

  const store = { getState, dispatch, subscribe, replaceReducer };

  if (typeof enhancer === 'function') {
    store.dispatch = enhancer(store);
  }

  return store;
}

// -----------------------------------------------------------------------
// Selectors with memoization
// -----------------------------------------------------------------------

function createSelector(...args) {
  const resultFn = args.pop();
  const inputSelectors = args;

  let lastInputs = null;
  let lastResult = undefined;

  return function memoizedSelector(state) {
    const inputs = inputSelectors.map((sel) => sel(state));
    if (lastInputs && inputs.every((val, i) => val === lastInputs[i])) {
      return lastResult;
    }
    lastInputs = inputs;
    lastResult = resultFn(...inputs);
    return lastResult;
  };
}

// -----------------------------------------------------------------------
// Slice (Redux Toolkit-style)
// -----------------------------------------------------------------------

function createSlice({ name, initialState, reducers }) {
  const actions = {};
  const handlerMap = {};

  for (const [key, fn] of Object.entries(reducers)) {
    const type = `${name}/${key}`;
    actions[key] = createAction(type);
    handlerMap[type] = fn;
  }

  const reducer = createReducer(initialState, handlerMap);

  return { name, reducer, actions };
}

// -----------------------------------------------------------------------
// Demo: todo app
// -----------------------------------------------------------------------

const todosSlice = createSlice({
  name: 'todos',
  initialState: { items: [], nextId: 1 },
  reducers: {
    add(state, action) {
      state.items = [...(state.items || []), { id: state.nextId, text: action.payload, done: false }];
      state.nextId = (state.nextId || 1) + 1;
    },
    toggle(state, action) {
      state.items = state.items.map((t) =>
        t.id === action.payload ? { ...t, done: !t.done } : t
      );
    },
    remove(state, action) {
      state.items = state.items.filter((t) => t.id !== action.payload);
    },
    clearCompleted(state) {
      state.items = state.items.filter((t) => !t.done);
    },
  },
});

const filterSlice = createSlice({
  name: 'filter',
  initialState: { value: 'all' },
  reducers: {
    set(state, action) {
      state.value = action.payload;
    },
  },
});

const rootReducer = combineReducers({
  todos: todosSlice.reducer,
  filter: filterSlice.reducer,
});

const store = createStore(
  rootReducer,
  applyMiddleware(thunkMiddleware, batchMiddleware)
);

// Selectors
const selectTodos = (state) => state.todos.items;
const selectFilter = (state) => state.filter.value;
const selectVisibleTodos = createSelector(selectTodos, selectFilter, (todos, filter) => {
  if (filter === 'active') return todos.filter((t) => !t.done);
  if (filter === 'completed') return todos.filter((t) => t.done);
  return todos;
});

// Usage
const { add, toggle, remove, clearCompleted } = todosSlice.actions;

store.subscribe(() => {
  const visible = selectVisibleTodos(store.getState());
  console.log('Visible todos:', visible.map((t) => `[${t.done ? 'x' : ' '}] ${t.text}`));
});

store.dispatch(add('Buy groceries'));
store.dispatch(add('Write unit tests'));
store.dispatch(add('Review PR'));
store.dispatch(toggle(1));
store.dispatch(filterSlice.actions.set('active'));
store.dispatch(clearCompleted());

console.log('Final state:', JSON.stringify(store.getState(), null, 2));
