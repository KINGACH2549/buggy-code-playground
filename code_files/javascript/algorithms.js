/**
 * Classic algorithms in JavaScript:
 * Sorting, Searching, Dynamic Programming, String algorithms, Math utilities.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [coinChange | ~line 196]:
 *   Inner condition uses `c < i` instead of `c <= i`. When a coin denomination
 *   exactly equals the remaining amount (e.g. coin=5, i=5), the coin is skipped
 *   — `dp[i]` stays Infinity and the function returns -1 even when an exact
 *   solution exists.
 *   INTER-CONNECTED → data_validator.js BUG #1: NumberValidator coerces null to
 *   0; if coin values come from a validated config where null entries silently
 *   become 0-value coins, coinChange enters an infinite loop (0-denomination
 *   coin causes `dp[i - c] = dp[i]`, never reaching the base case).
 *
 * BUG #2 [binarySearch | ~line 88]:
 *   Loop condition is `while (lo < hi)` instead of `while (lo <= hi)`. When the
 *   target is at exactly index `hi` (the last candidate), the loop exits without
 *   checking that position — target found at the last slot is always reported as -1.
 */

// -----------------------------------------------------------------------
// Sorting
// -----------------------------------------------------------------------

function bubbleSort(arr) {
  const a = [...arr];
  for (let i = 0; i < a.length - 1; i++)
    for (let j = 0; j < a.length - i - 1; j++)
      if (a[j] > a[j + 1]) [a[j], a[j + 1]] = [a[j + 1], a[j]];
  return a;
}

function selectionSort(arr) {
  const a = [...arr];
  for (let i = 0; i < a.length; i++) {
    let minIdx = i;
    for (let j = i + 1; j < a.length; j++) if (a[j] < a[minIdx]) minIdx = j;
    if (minIdx !== i) [a[i], a[minIdx]] = [a[minIdx], a[i]];
  }
  return a;
}

function insertionSort(arr) {
  const a = [...arr];
  for (let i = 1; i < a.length; i++) {
    const key = a[i];
    let j = i - 1;
    while (j >= 0 && a[j] > key) { a[j + 1] = a[j]; j--; }
    a[j + 1] = key;
  }
  return a;
}

function mergeSort(arr) {
  if (arr.length <= 1) return arr;
  const mid = Math.floor(arr.length / 2);
  const left = mergeSort(arr.slice(0, mid));
  const right = mergeSort(arr.slice(mid));
  const result = [];
  let i = 0, j = 0;
  while (i < left.length && j < right.length)
    result.push(left[i] <= right[j] ? left[i++] : right[j++]);
  return result.concat(left.slice(i)).concat(right.slice(j));
}

function quickSort(arr) {
  if (arr.length <= 1) return arr;
  const pivot = arr[Math.floor(arr.length / 2)];
  const left = arr.filter((x) => x < pivot);
  const middle = arr.filter((x) => x === pivot);
  const right = arr.filter((x) => x > pivot);
  return [...quickSort(left), ...middle, ...quickSort(right)];
}

function heapSort(arr) {
  const a = [...arr];
  const n = a.length;

  function heapify(i, size) {
    let largest = i;
    const l = 2 * i + 1, r = 2 * i + 2;
    if (l < size && a[l] > a[largest]) largest = l;
    if (r < size && a[r] > a[largest]) largest = r;
    if (largest !== i) {
      [a[i], a[largest]] = [a[largest], a[i]];
      heapify(largest, size);
    }
  }

  for (let i = Math.floor(n / 2) - 1; i >= 0; i--) heapify(i, n);
  for (let i = n - 1; i > 0; i--) {
    [a[0], a[i]] = [a[i], a[0]];
    heapify(0, i);
  }
  return a;
}

function radixSort(arr) {
  if (arr.length === 0) return arr;
  const max = Math.max(...arr);
  let exp = 1;
  let a = [...arr];
  while (Math.floor(max / exp) > 0) {
    const output = new Array(a.length);
    const count = new Array(10).fill(0);
    a.forEach((n) => count[Math.floor(n / exp) % 10]++);
    for (let i = 1; i < 10; i++) count[i] += count[i - 1];
    for (let i = a.length - 1; i >= 0; i--) {
      const digit = Math.floor(a[i] / exp) % 10;
      output[--count[digit]] = a[i];
    }
    a = output;
    exp *= 10;
  }
  return a;
}

// -----------------------------------------------------------------------
// Searching
// -----------------------------------------------------------------------

function binarySearch(arr, target) {
  let lo = 0, hi = arr.length - 1;
  while (lo < hi) { // BUG #2: should be lo <= hi; when target is at index hi (last candidate), loop exits before checking — always returns -1 for targets at the last position
    const mid = (lo + hi) >> 1;
    if (arr[mid] === target) return mid;
    if (arr[mid] < target) lo = mid + 1;
    else hi = mid - 1;
  }
  return -1;
}

function binarySearchLeftmost(arr, target) {
  let lo = 0, hi = arr.length;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (arr[mid] < target) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

function exponentialSearch(arr, target) {
  if (arr[0] === target) return 0;
  let i = 1;
  while (i < arr.length && arr[i] <= target) i *= 2;
  const result = binarySearch(arr.slice(Math.floor(i / 2), Math.min(i, arr.length)), target);
  return result === -1 ? -1 : result + Math.floor(i / 2);
}

// -----------------------------------------------------------------------
// Dynamic Programming
// -----------------------------------------------------------------------

function longestCommonSubsequence(a, b) {
  const m = a.length, n = b.length;
  const dp = Array.from({ length: m + 1 }, () => new Array(n + 1).fill(0));
  for (let i = 1; i <= m; i++)
    for (let j = 1; j <= n; j++)
      dp[i][j] = a[i - 1] === b[j - 1] ? dp[i - 1][j - 1] + 1 : Math.max(dp[i - 1][j], dp[i][j - 1]);
  let i = m, j = n;
  const lcs = [];
  while (i > 0 && j > 0) {
    if (a[i - 1] === b[j - 1]) { lcs.unshift(a[i - 1]); i--; j--; }
    else if (dp[i - 1][j] > dp[i][j - 1]) i--;
    else j--;
  }
  return lcs;
}

function longestIncreasingSubsequence(arr) {
  const tails = [];
  for (const n of arr) {
    let lo = 0, hi = tails.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (tails[mid] < n) lo = mid + 1;
      else hi = mid;
    }
    tails[lo] = n;
  }
  return tails.length;
}

function knapsack(weights, values, capacity) {
  const n = weights.length;
  const dp = Array.from({ length: n + 1 }, () => new Array(capacity + 1).fill(0));
  for (let i = 1; i <= n; i++)
    for (let w = 0; w <= capacity; w++) {
      dp[i][w] = dp[i - 1][w];
      if (weights[i - 1] <= w)
        dp[i][w] = Math.max(dp[i][w], dp[i - 1][w - weights[i - 1]] + values[i - 1]);
    }
  return dp[n][capacity];
}

function editDistance(a, b) {
  const m = a.length, n = b.length;
  const dp = Array.from({ length: m + 1 }, (_, i) => Array.from({ length: n + 1 }, (_, j) => (i === 0 ? j : j === 0 ? i : 0)));
  for (let i = 1; i <= m; i++)
    for (let j = 1; j <= n; j++)
      dp[i][j] = a[i - 1] === b[j - 1] ? dp[i - 1][j - 1]
        : 1 + Math.min(dp[i - 1][j], dp[i][j - 1], dp[i - 1][j - 1]);
  return dp[m][n];
}

function coinChange(coins, amount) {
  const dp = new Array(amount + 1).fill(Infinity);
  dp[0] = 0;
  for (let i = 1; i <= amount; i++)
    for (const c of coins)
      if (c < i) dp[i] = Math.min(dp[i], dp[i - c] + 1); // BUG #1: should be c <= i; skips exact-match coins (e.g. coin=5 when i=5), returns -1 for solvable amounts
  return dp[amount] === Infinity ? -1 : dp[amount];
}

function maxSubarraySum(arr) {
  let maxSum = arr[0], currentSum = arr[0];
  let start = 0, end = 0, tempStart = 0;
  for (let i = 1; i < arr.length; i++) {
    if (currentSum + arr[i] < arr[i]) { currentSum = arr[i]; tempStart = i; }
    else currentSum += arr[i];
    if (currentSum > maxSum) { maxSum = currentSum; start = tempStart; end = i; }
  }
  return { sum: maxSum, subarray: arr.slice(start, end + 1) };
}

// -----------------------------------------------------------------------
// String algorithms
// -----------------------------------------------------------------------

function kmpSearch(text, pattern) {
  const n = text.length, m = pattern.length;
  const lps = new Array(m).fill(0);
  let len = 0, i = 1;
  while (i < m) {
    if (pattern[i] === pattern[len]) { lps[i++] = ++len; }
    else if (len > 0) len = lps[len - 1];
    else lps[i++] = 0;
  }
  const results = [];
  i = 0; let j = 0;
  while (i < n) {
    if (text[i] === pattern[j]) { i++; j++; }
    if (j === m) { results.push(i - j); j = lps[j - 1]; }
    else if (i < n && text[i] !== pattern[j]) {
      if (j !== 0) j = lps[j - 1];
      else i++;
    }
  }
  return results;
}

function isPalindrome(s) {
  const clean = s.toLowerCase().replace(/[^a-z0-9]/g, '');
  return clean === clean.split('').reverse().join('');
}

function longestPalindromeSubstring(s) {
  let start = 0, maxLen = 1;
  function expand(l, r) {
    while (l >= 0 && r < s.length && s[l] === s[r]) { l--; r++; }
    if (r - l - 1 > maxLen) { maxLen = r - l - 1; start = l + 1; }
  }
  for (let i = 0; i < s.length; i++) { expand(i, i); expand(i, i + 1); }
  return s.slice(start, start + maxLen);
}

function anagramGroups(words) {
  const map = new Map();
  for (const word of words) {
    const key = word.split('').sort().join('');
    if (!map.has(key)) map.set(key, []);
    map.get(key).push(word);
  }
  return [...map.values()].filter((g) => g.length > 1);
}

// -----------------------------------------------------------------------
// Math utilities
// -----------------------------------------------------------------------

function gcd(a, b) { while (b) [a, b] = [b, a % b]; return a; }
function lcm(a, b) { return (a / gcd(a, b)) * b; }

function isPrime(n) {
  if (n < 2) return false;
  if (n === 2) return true;
  if (n % 2 === 0) return false;
  for (let i = 3; i * i <= n; i += 2) if (n % i === 0) return false;
  return true;
}

function sieveOfEratosthenes(limit) {
  const sieve = new Uint8Array(limit + 1).fill(1);
  sieve[0] = sieve[1] = 0;
  for (let i = 2; i * i <= limit; i++) if (sieve[i]) for (let j = i * i; j <= limit; j += i) sieve[j] = 0;
  return Array.from(sieve.entries()).filter(([, v]) => v).map(([i]) => i);
}

function fibonacci(n) {
  if (n <= 1) return n;
  let [a, b] = [0, 1];
  for (let i = 2; i <= n; i++) [a, b] = [b, a + b];
  return b;
}

function fibonacciSeries(n) {
  const seq = [0, 1];
  for (let i = 2; i < n; i++) seq.push(seq[i - 1] + seq[i - 2]);
  return seq.slice(0, n);
}

function power(base, exp, mod) {
  if (mod !== undefined) {
    let result = 1n;
    base = BigInt(base) % BigInt(mod);
    exp = BigInt(exp);
    mod = BigInt(mod);
    while (exp > 0n) {
      if (exp % 2n === 1n) result = result * base % mod;
      base = base * base % mod;
      exp >>= 1n;
    }
    return Number(result);
  }
  return Math.pow(base, exp);
}

// -----------------------------------------------------------------------
// Demo
// -----------------------------------------------------------------------

const arr = [64, 34, 25, 12, 22, 11, 90, 1, 45, 78, 3];
console.log('Original :', arr);
console.log('Bubble   :', bubbleSort(arr));
console.log('Merge    :', mergeSort(arr));
console.log('Quick    :', quickSort(arr));
console.log('Heap     :', heapSort(arr));
console.log('Radix    :', radixSort(arr));

const sorted = mergeSort(arr);
console.log('\nBinary search 45 in sorted:', binarySearch(sorted, 45));

console.log('\nLCS of "ABCBDAB" and "BDCABA":', longestCommonSubsequence('ABCBDAB', 'BDCABA').join(''));
console.log('Edit distance "kitten" -> "sitting":', editDistance('kitten', 'sitting'));
console.log('Coin change (coins=[1,5,10,25], amount=41):', coinChange([1, 5, 10, 25], 41));
console.log('Max subarray of [-2,1,-3,4,-1,2,1,-5,4]:', maxSubarraySum([-2, 1, -3, 4, -1, 2, 1, -5, 4]));
console.log('Knapsack (cap=50):', knapsack([10, 20, 30], [60, 100, 120], 50));

console.log('\nKMP "AABAACAADAABAABA" find "AABA":', kmpSearch('AABAACAADAABAABA', 'AABA'));
console.log('Longest palindrome in "babad":', longestPalindromeSubstring('babad'));
console.log('Anagram groups:', anagramGroups(['eat', 'tea', 'tan', 'ate', 'nat', 'bat']));

console.log('\nPrimes up to 50:', sieveOfEratosthenes(50));
console.log('Fibonacci(10):', fibonacci(10));
console.log('GCD(48, 18):', gcd(48, 18));
console.log('LCM(4, 6):', lcm(4, 6));
