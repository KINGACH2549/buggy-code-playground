/**
 * Schema-based data validation library.
 * Supports: string, number, boolean, array, object, union, optional,
 * custom rules, nested schemas, and detailed error messages.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [NumberValidator._validate | ~line 141]:
 *   `Number(null)` → 0, `Number(false)` → 0, `Number("")` → 0. These values
 *   pass the `isNaN` check and are accepted as valid numbers. Only explicit
 *   NaN-producing inputs (e.g. "abc") are rejected. Null fields in JSON
 *   silently become 0 instead of failing validation.
 *   INTER-CONNECTED → http_client.js BUG #1: LRUCache eviction doesn't remove
 *   stale keys from #order; if numeric config values (timeout, port) are
 *   validated with this validator, null configs silently become 0-timeout
 *   requests AND the cache fills with stale entries simultaneously.
 *
 * BUG #2 [ObjectValidator.extend | ~line 241]:
 *   `extend` creates a new ObjectValidator but does NOT forward `this.#strict`
 *   to the new instance. Extended schemas always operate in non-strict mode,
 *   silently accepting unknown keys even when the base schema was `.strict()`.
 */

// -----------------------------------------------------------------------
// ValidationError
// -----------------------------------------------------------------------

class ValidationError extends Error {
  constructor(message, path = [], value = undefined) {
    super(message);
    this.name = 'ValidationError';
    this.path = path;
    this.value = value;
  }

  get pathString() {
    return this.path.length ? this.path.join('.') : '(root)';
  }

  toString() {
    return `ValidationError at "${this.pathString}": ${this.message}`;
  }
}

class ValidationResult {
  constructor(value, errors = []) {
    this.value = value;
    this.errors = errors;
  }

  get success() { return this.errors.length === 0; }

  getOrThrow() {
    if (!this.success) throw this.errors[0];
    return this.value;
  }
}

// -----------------------------------------------------------------------
// Base validator
// -----------------------------------------------------------------------

class Validator {
  #rules = [];
  #label = '';
  #transform = null;
  #defaultValue = undefined;
  #hasDefault = false;

  label(name) { this.#label = name; return this; }
  default(value) { this.#defaultValue = value; this.#hasDefault = true; return this; }
  transform(fn) { this.#transform = fn; return this; }

  addRule(fn, message) {
    this.#rules.push({ fn, message });
    return this;
  }

  refine(fn, message = 'Custom validation failed') {
    return this.addRule(fn, message);
  }

  _validate(value, path) {
    throw new Error('_validate must be implemented by subclass');
  }

  validate(value, path = []) {
    if (value === undefined || value === null) {
      if (this.#hasDefault) {
        value = typeof this.#defaultValue === 'function'
          ? this.#defaultValue()
          : this.#defaultValue;
      }
    }

    const errors = [];
    let result;

    try {
      result = this._validate(value, path);
    } catch (e) {
      if (e instanceof ValidationError) errors.push(e);
      else errors.push(new ValidationError(e.message, path, value));
      return new ValidationResult(value, errors);
    }

    for (const { fn, message } of this.#rules) {
      if (!fn(result)) {
        errors.push(new ValidationError(
          typeof message === 'function' ? message(result) : message,
          path, result
        ));
      }
    }

    if (errors.length === 0 && this.#transform) {
      result = this.#transform(result);
    }

    return new ValidationResult(result, errors);
  }

  parse(value) {
    return this.validate(value).getOrThrow();
  }

  safeParse(value) {
    return this.validate(value);
  }
}

// -----------------------------------------------------------------------
// Primitives
// -----------------------------------------------------------------------

class StringValidator extends Validator {
  _validate(value, path) {
    if (typeof value !== 'string') throw new ValidationError(`Expected string, got ${typeof value}`, path, value);
    return value;
  }

  min(n) { return this.addRule((v) => v.length >= n, `Must be at least ${n} characters`); }
  max(n) { return this.addRule((v) => v.length <= n, `Must be at most ${n} characters`); }
  length(n) { return this.addRule((v) => v.length === n, `Must be exactly ${n} characters`); }
  email() { return this.addRule((v) => /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(v), 'Must be a valid email'); }
  url() { return this.addRule((v) => { try { new URL(v); return true; } catch { return false; } }, 'Must be a valid URL'); }
  regex(re, msg = 'Invalid format') { return this.addRule((v) => re.test(v), msg); }
  nonempty() { return this.addRule((v) => v.length > 0, 'Cannot be empty'); }
  trim() { return this.transform((v) => v.trim()); }
  lowercase() { return this.transform((v) => v.toLowerCase()); }
  uppercase() { return this.transform((v) => v.toUpperCase()); }
  enum(...values) { return this.addRule((v) => values.includes(v), `Must be one of: ${values.join(', ')}`); }
}

class NumberValidator extends Validator {
  _validate(value, path) {
    const n = Number(value); // BUG #1: Number(null)=0, Number("")=0, Number(false)=0 all pass; only proper NaN inputs are caught
    if (isNaN(n)) throw new ValidationError(`Expected number, got "${value}"`, path, value);
    return n;
  }

  min(n) { return this.addRule((v) => v >= n, `Must be >= ${n}`); }
  max(n) { return this.addRule((v) => v <= n, `Must be <= ${n}`); }
  positive() { return this.addRule((v) => v > 0, 'Must be positive'); }
  negative() { return this.addRule((v) => v < 0, 'Must be negative'); }
  integer() { return this.addRule((v) => Number.isInteger(v), 'Must be an integer'); }
  between(lo, hi) { return this.addRule((v) => v >= lo && v <= hi, `Must be between ${lo} and ${hi}`); }
  multipleOf(n) { return this.addRule((v) => v % n === 0, `Must be a multiple of ${n}`); }
}

class BooleanValidator extends Validator {
  _validate(value, path) {
    if (typeof value !== 'boolean') throw new ValidationError(`Expected boolean, got ${typeof value}`, path, value);
    return value;
  }

  isTrue() { return this.addRule((v) => v === true, 'Must be true'); }
  isFalse() { return this.addRule((v) => v === false, 'Must be false'); }
}

class DateValidator extends Validator {
  _validate(value, path) {
    const d = value instanceof Date ? value : new Date(value);
    if (isNaN(d.getTime())) throw new ValidationError('Invalid date', path, value);
    return d;
  }

  after(date) { return this.addRule((v) => v > new Date(date), `Must be after ${date}`); }
  before(date) { return this.addRule((v) => v < new Date(date), `Must be before ${date}`); }
}

// -----------------------------------------------------------------------
// Composite
// -----------------------------------------------------------------------

class ArrayValidator extends Validator {
  #itemValidator;

  constructor(itemValidator) {
    super();
    this.#itemValidator = itemValidator;
  }

  _validate(value, path) {
    if (!Array.isArray(value)) throw new ValidationError(`Expected array, got ${typeof value}`, path, value);
    const errors = [];
    const parsed = value.map((item, i) => {
      const result = this.#itemValidator.validate(item, [...path, i]);
      if (!result.success) errors.push(...result.errors);
      return result.value;
    });
    if (errors.length) throw errors[0];
    return parsed;
  }

  min(n) { return this.addRule((v) => v.length >= n, `Array must have at least ${n} items`); }
  max(n) { return this.addRule((v) => v.length <= n, `Array must have at most ${n} items`); }
  nonempty() { return this.addRule((v) => v.length > 0, 'Array cannot be empty'); }
  unique() { return this.addRule((v) => new Set(v).size === v.length, 'Array items must be unique'); }
}

class ObjectValidator extends Validator {
  #shape;
  #strict;

  constructor(shape, strict = false) {
    super();
    this.#shape = shape;
    this.#strict = strict;
  }

  strict() { this.#strict = true; return this; }

  _validate(value, path) {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      throw new ValidationError(`Expected object, got ${Array.isArray(value) ? 'array' : typeof value}`, path, value);
    }

    if (this.#strict) {
      const extra = Object.keys(value).filter((k) => !(k in this.#shape));
      if (extra.length) throw new ValidationError(`Unknown keys: ${extra.join(', ')}`, path, value);
    }

    const errors = [];
    const out = {};

    for (const [key, validator] of Object.entries(this.#shape)) {
      const result = validator.validate(value[key], [...path, key]);
      if (!result.success) errors.push(...result.errors);
      else if (result.value !== undefined) out[key] = result.value;
    }

    if (errors.length) throw errors[0];
    return out;
  }

  extend(extraShape) {
    return new ObjectValidator({ ...this.#shape, ...extraShape }); // BUG #2: missing this.#strict as second arg; extended schemas always non-strict, accepting unknown keys silently
  }

  pick(...keys) {
    const picked = Object.fromEntries(keys.map((k) => [k, this.#shape[k]]).filter(([, v]) => v));
    return new ObjectValidator(picked);
  }

  omit(...keys) {
    const keySet = new Set(keys);
    const remaining = Object.fromEntries(Object.entries(this.#shape).filter(([k]) => !keySet.has(k)));
    return new ObjectValidator(remaining);
  }
}

class OptionalValidator extends Validator {
  #inner;

  constructor(inner) {
    super();
    this.#inner = inner;
  }

  _validate(value, path) {
    if (value === undefined || value === null) return undefined;
    return this.#inner._validate(value, path);
  }
}

class UnionValidator extends Validator {
  #variants;

  constructor(...variants) {
    super();
    this.#variants = variants;
  }

  _validate(value, path) {
    for (const v of this.#variants) {
      const result = v.validate(value, path);
      if (result.success) return result.value;
    }
    throw new ValidationError(`Value does not match any union variant`, path, value);
  }
}

// -----------------------------------------------------------------------
// Schema factory
// -----------------------------------------------------------------------

const z = {
  string: () => new StringValidator(),
  number: () => new NumberValidator(),
  boolean: () => new BooleanValidator(),
  date: () => new DateValidator(),
  array: (item) => new ArrayValidator(item),
  object: (shape) => new ObjectValidator(shape),
  optional: (inner) => new OptionalValidator(inner),
  union: (...variants) => new UnionValidator(...variants),
};

// -----------------------------------------------------------------------
// Demo
// -----------------------------------------------------------------------

const UserSchema = z.object({
  id: z.number().integer().positive(),
  name: z.string().nonempty().max(100).trim(),
  email: z.string().email().lowercase(),
  age: z.optional(z.number().integer().between(0, 150)),
  role: z.string().enum('admin', 'user', 'moderator').default('user'),
  tags: z.array(z.string().nonempty()).unique().default(() => []),
  address: z.optional(z.object({
    street: z.string().nonempty(),
    city: z.string().nonempty(),
    zip: z.string().regex(/^\d{5}(-\d{4})?$/, 'Invalid ZIP code'),
  })),
});

const inputs = [
  {
    id: 1,
    name: '  Alice  ',
    email: 'ALICE@EXAMPLE.COM',
    age: 30,
    role: 'admin',
    tags: ['typescript', 'nodejs'],
    address: { street: '123 Main St', city: 'Springfield', zip: '12345' },
  },
  { id: 'bad', name: '', email: 'not-an-email', role: 'superuser' },
];

for (const input of inputs) {
  const result = UserSchema.safeParse(input);
  if (result.success) {
    console.log('Valid:', JSON.stringify(result.value, null, 2));
  } else {
    console.error('Invalid:', result.errors.map((e) => e.toString()).join('\n'));
  }
}
