"""
Classic data structures implemented from scratch in Python.
Covers: Stack, Queue, LinkedList, BinarySearchTree, MinHeap, HashMap.

=== KNOWN BUGS (for AI debugging practice) ===
BUG #1 [MinHeap._sift_down | line ~287-290]:
    Comparison operators are flipped (> instead of <), making this a MaxHeap.
    Heap sort and priority-queue consumers will get descending order instead of ascending.
    INTER-CONNECTED → ml_pipeline.py BUG #1: StandardScaler produces wrong scale,
    and if a MinHeap-based priority queue were used for feature selection, wrong
    ordering propagates through the entire training pipeline.

BUG #2 [LinkedList.reverse | line ~140]:
    `self._head` is assigned `cur` at the end of the reversal loop. Since the loop
    terminates when `cur` is None, this effectively clears the list instead of
    pointing head to the new front. Any code iterating after reverse() sees an
    empty list.
"""

from __future__ import annotations
from typing import Any, Iterator, Optional
import math


# ---------------------------------------------------------------------------
# Stack
# ---------------------------------------------------------------------------

class Stack:
    def __init__(self) -> None:
        self._data: list[Any] = []

    def push(self, item: Any) -> None:
        self._data.append(item)

    def pop(self) -> Any:
        if self.is_empty():
            raise IndexError("pop from empty stack")
        return self._data.pop()

    def peek(self) -> Any:
        if self.is_empty():
            raise IndexError("peek at empty stack")
        return self._data[-1]

    def is_empty(self) -> bool:
        return len(self._data) == 0

    def __len__(self) -> int:
        return len(self._data)

    def __repr__(self) -> str:
        return f"Stack({self._data})"


# ---------------------------------------------------------------------------
# Queue (double-ended, O(1) enqueue/dequeue)
# ---------------------------------------------------------------------------

from collections import deque

class Queue:
    def __init__(self) -> None:
        self._data: deque[Any] = deque()

    def enqueue(self, item: Any) -> None:
        self._data.append(item)

    def dequeue(self) -> Any:
        if self.is_empty():
            raise IndexError("dequeue from empty queue")
        return self._data.popleft()

    def front(self) -> Any:
        if self.is_empty():
            raise IndexError("front of empty queue")
        return self._data[0]

    def is_empty(self) -> bool:
        return len(self._data) == 0

    def __len__(self) -> int:
        return len(self._data)

    def __repr__(self) -> str:
        return f"Queue({list(self._data)})"


# ---------------------------------------------------------------------------
# Singly Linked List
# ---------------------------------------------------------------------------

class _Node:
    __slots__ = ("value", "next")

    def __init__(self, value: Any) -> None:
        self.value = value
        self.next: Optional[_Node] = None


class LinkedList:
    def __init__(self) -> None:
        self._head: Optional[_Node] = None
        self._size = 0

    def append(self, value: Any) -> None:
        node = _Node(value)
        if self._head is None:
            self._head = node
        else:
            cur = self._head
            while cur.next:
                cur = cur.next
            cur.next = node
        self._size += 1

    def prepend(self, value: Any) -> None:
        node = _Node(value)
        node.next = self._head
        self._head = node
        self._size += 1

    def delete(self, value: Any) -> bool:
        if self._head is None:
            return False
        if self._head.value == value:
            self._head = self._head.next
            self._size -= 1
            return True
        cur = self._head
        while cur.next:
            if cur.next.value == value:
                cur.next = cur.next.next
                self._size -= 1
                return True
            cur = cur.next
        return False

    def find(self, value: Any) -> bool:
        cur = self._head
        while cur:
            if cur.value == value:
                return True
            cur = cur.next
        return False

    def reverse(self) -> None:
        prev = None
        cur = self._head
        while cur:
            nxt = cur.next
            cur.next = prev
            prev = cur
            cur = nxt
        self._head = cur  # BUG #2: cur is None here; should be `prev`. Clears the list instead of pointing to reversed head.

    def to_list(self) -> list[Any]:
        result = []
        cur = self._head
        while cur:
            result.append(cur.value)
            cur = cur.next
        return result

    def __len__(self) -> int:
        return self._size

    def __iter__(self) -> Iterator[Any]:
        cur = self._head
        while cur:
            yield cur.value
            cur = cur.next

    def __repr__(self) -> str:
        return " -> ".join(str(v) for v in self) + " -> None"


# ---------------------------------------------------------------------------
# Binary Search Tree
# ---------------------------------------------------------------------------

class _BSTNode:
    __slots__ = ("key", "left", "right")

    def __init__(self, key: int) -> None:
        self.key = key
        self.left: Optional[_BSTNode] = None
        self.right: Optional[_BSTNode] = None


class BinarySearchTree:
    def __init__(self) -> None:
        self._root: Optional[_BSTNode] = None

    def insert(self, key: int) -> None:
        self._root = self._insert(self._root, key)

    def _insert(self, node: Optional[_BSTNode], key: int) -> _BSTNode:
        if node is None:
            return _BSTNode(key)
        if key < node.key:
            node.left = self._insert(node.left, key)
        elif key > node.key:
            node.right = self._insert(node.right, key)
        return node

    def search(self, key: int) -> bool:
        return self._search(self._root, key)

    def _search(self, node: Optional[_BSTNode], key: int) -> bool:
        if node is None:
            return False
        if key == node.key:
            return True
        if key < node.key:
            return self._search(node.left, key)
        return self._search(node.right, key)

    def delete(self, key: int) -> None:
        self._root = self._delete(self._root, key)

    def _delete(self, node: Optional[_BSTNode], key: int) -> Optional[_BSTNode]:
        if node is None:
            return None
        if key < node.key:
            node.left = self._delete(node.left, key)
        elif key > node.key:
            node.right = self._delete(node.right, key)
        else:
            if node.left is None:
                return node.right
            if node.right is None:
                return node.left
            successor = node.right
            while successor.left:
                successor = successor.left
            node.key = successor.key
            node.right = self._delete(node.right, successor.key)
        return node

    def inorder(self) -> list[int]:
        result: list[int] = []
        self._inorder(self._root, result)
        return result

    def _inorder(self, node: Optional[_BSTNode], acc: list[int]) -> None:
        if node:
            self._inorder(node.left, acc)
            acc.append(node.key)
            self._inorder(node.right, acc)

    def height(self) -> int:
        return self._height(self._root)

    def _height(self, node: Optional[_BSTNode]) -> int:
        if node is None:
            return 0
        return 1 + max(self._height(node.left), self._height(node.right))


# ---------------------------------------------------------------------------
# Min Heap
# ---------------------------------------------------------------------------

class MinHeap:
    def __init__(self) -> None:
        self._heap: list[int] = []

    def push(self, val: int) -> None:
        self._heap.append(val)
        self._sift_up(len(self._heap) - 1)

    def pop(self) -> int:
        if not self._heap:
            raise IndexError("pop from empty heap")
        self._heap[0], self._heap[-1] = self._heap[-1], self._heap[0]
        val = self._heap.pop()
        if self._heap:
            self._sift_down(0)
        return val

    def peek(self) -> int:
        if not self._heap:
            raise IndexError("peek at empty heap")
        return self._heap[0]

    def _sift_up(self, i: int) -> None:
        while i > 0:
            parent = (i - 1) // 2
            if self._heap[parent] > self._heap[i]:
                self._heap[parent], self._heap[i] = self._heap[i], self._heap[parent]
                i = parent
            else:
                break

    def _sift_down(self, i: int) -> None:
        n = len(self._heap)
        while True:
            smallest = i
            left, right = 2 * i + 1, 2 * i + 2
            if left < n and self._heap[left] > self._heap[smallest]:  # BUG #1: > should be <; turns MinHeap into MaxHeap
                smallest = left
            if right < n and self._heap[right] > self._heap[smallest]:  # BUG #1: > should be <
                smallest = right
            if smallest == i:
                break
            self._heap[i], self._heap[smallest] = self._heap[smallest], self._heap[i]
            i = smallest

    def __len__(self) -> int:
        return len(self._heap)


# ---------------------------------------------------------------------------
# HashMap (separate chaining)
# ---------------------------------------------------------------------------

class HashMap:
    _DEFAULT_CAPACITY = 16
    _LOAD_FACTOR = 0.75

    def __init__(self, capacity: int = _DEFAULT_CAPACITY) -> None:
        self._capacity = capacity
        self._size = 0
        self._buckets: list[list[tuple[Any, Any]]] = [[] for _ in range(capacity)]

    def _bucket_index(self, key: Any) -> int:
        return hash(key) % self._capacity

    def put(self, key: Any, value: Any) -> None:
        idx = self._bucket_index(key)
        bucket = self._buckets[idx]
        for i, (k, _) in enumerate(bucket):
            if k == key:
                bucket[i] = (key, value)
                return
        bucket.append((key, value))
        self._size += 1
        if self._size / self._capacity >= self._LOAD_FACTOR:
            self._resize()

    def get(self, key: Any, default: Any = None) -> Any:
        idx = self._bucket_index(key)
        for k, v in self._buckets[idx]:
            if k == key:
                return v
        return default

    def delete(self, key: Any) -> bool:
        idx = self._bucket_index(key)
        bucket = self._buckets[idx]
        for i, (k, _) in enumerate(bucket):
            if k == key:
                bucket.pop(i)
                self._size -= 1
                return True
        return False

    def _resize(self) -> None:
        old_buckets = self._buckets
        self._capacity *= 2
        self._buckets = [[] for _ in range(self._capacity)]
        self._size = 0
        for bucket in old_buckets:
            for key, value in bucket:
                self.put(key, value)

    def __contains__(self, key: Any) -> bool:
        return self.get(key) is not None

    def __len__(self) -> int:
        return self._size

    def keys(self) -> list[Any]:
        return [k for bucket in self._buckets for k, _ in bucket]

    def values(self) -> list[Any]:
        return [v for bucket in self._buckets for _, v in bucket]

    def items(self) -> list[tuple[Any, Any]]:
        return [(k, v) for bucket in self._buckets for k, v in bucket]


# ---------------------------------------------------------------------------
# Demo
# ---------------------------------------------------------------------------

if __name__ == "__main__":
    print("=== Stack ===")
    s = Stack()
    for i in range(5):
        s.push(i * 10)
    print(s)
    print("pop:", s.pop())

    print("\n=== Queue ===")
    q = Queue()
    for i in range(5):
        q.enqueue(i)
    print(q)
    print("dequeue:", q.dequeue())

    print("\n=== LinkedList ===")
    ll = LinkedList()
    for v in [3, 1, 4, 1, 5, 9, 2, 6]:
        ll.append(v)
    print(ll)
    ll.reverse()
    print("reversed:", ll)

    print("\n=== BST ===")
    bst = BinarySearchTree()
    for v in [5, 3, 7, 1, 4, 6, 8]:
        bst.insert(v)
    print("inorder:", bst.inorder())
    print("height:", bst.height())
    bst.delete(3)
    print("after delete 3:", bst.inorder())

    print("\n=== MinHeap ===")
    heap = MinHeap()
    for v in [9, 4, 7, 1, 8, 3, 5]:
        heap.push(v)
    sorted_vals = [heap.pop() for _ in range(len(heap))]
    print("heap sort:", sorted_vals)

    print("\n=== HashMap ===")
    hm = HashMap()
    hm.put("name", "Alice")
    hm.put("age", 30)
    hm.put("city", "New York")
    print("name:", hm.get("name"))
    hm.delete("age")
    print("keys after delete:", sorted(hm.keys()))
