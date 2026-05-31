import java.util.*;
import java.util.stream.*;

/**
 * Graph algorithms: BFS, DFS, Dijkstra, Bellman-Ford, Floyd-Warshall,
 * Topological Sort, Kruskal's MST, and cycle detection.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [dijkstra | ~line 150]:
 *   `nd` is declared as `int` instead of `long`. When dist[u] is
 *   Integer.MAX_VALUE and e.weight() > 0 the addition overflows to a large
 *   negative number, which then compares as "shorter" than any real distance
 *   and corrupts every subsequent path.
 *   INTER-CONNECTED → DesignPatterns.java BUG #1: BubbleSort inner-loop bound
 *   is `j < n - i` (should be `n - i - 1`) — IndexOutOfBoundsException on
 *   first pass. Both are off-by-one / arithmetic-overflow bugs that must be
 *   fixed together when the graph library is used alongside sorted output.
 *
 * BUG #2 [bellmanFord | ~line 169]:
 *   dist[source] is initialised to 1 instead of 0. All shortest-path distances
 *   are 1 unit too large; the source-to-source distance is reported as 1.
 *   INTER-CONNECTED → StudentManagement.java BUG #1: unweighted getGradePoints
 *   produces wrong credit sums; combining wrong path weights with wrong credit
 *   weights gives doubly-incorrect prerequisite analysis.
 */
public class GraphAlgorithms {

    // -----------------------------------------------------------------------
    // Edge
    // -----------------------------------------------------------------------

    public record Edge(int from, int to, int weight) {
        @Override
        public String toString() {
            return String.format("(%d->%d w=%d)", from, to, weight);
        }
    }

    // -----------------------------------------------------------------------
    // Graph (adjacency list)
    // -----------------------------------------------------------------------

    public static class Graph {
        private final int vertices;
        private final boolean directed;
        private final List<List<Edge>> adj;

        public Graph(int vertices, boolean directed) {
            this.vertices = vertices;
            this.directed = directed;
            this.adj = new ArrayList<>();
            for (int i = 0; i < vertices; i++) adj.add(new ArrayList<>());
        }

        public void addEdge(int from, int to, int weight) {
            adj.get(from).add(new Edge(from, to, weight));
            if (!directed) adj.get(to).add(new Edge(to, from, weight));
        }

        public void addEdge(int from, int to) { addEdge(from, to, 1); }

        public List<Edge> neighbors(int v) { return adj.get(v); }
        public int vertices() { return vertices; }

        public List<Edge> allEdges() {
            List<Edge> edges = new ArrayList<>();
            for (List<Edge> list : adj) edges.addAll(list);
            return edges;
        }

        public Graph reversed() {
            Graph rev = new Graph(vertices, directed);
            for (int u = 0; u < vertices; u++)
                for (Edge e : adj.get(u)) rev.addEdge(e.to(), e.from(), e.weight());
            return rev;
        }
    }

    // -----------------------------------------------------------------------
    // BFS
    // -----------------------------------------------------------------------

    public static List<Integer> bfs(Graph g, int start) {
        List<Integer> order = new ArrayList<>();
        boolean[] visited = new boolean[g.vertices()];
        Queue<Integer> queue = new ArrayDeque<>();
        visited[start] = true;
        queue.add(start);
        while (!queue.isEmpty()) {
            int u = queue.poll();
            order.add(u);
            for (Edge e : g.neighbors(u)) {
                if (!visited[e.to()]) {
                    visited[e.to()] = true;
                    queue.add(e.to());
                }
            }
        }
        return order;
    }

    public static int[] bfsDistances(Graph g, int start) {
        int[] dist = new int[g.vertices()];
        Arrays.fill(dist, -1);
        dist[start] = 0;
        Queue<Integer> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (Edge e : g.neighbors(u)) {
                if (dist[e.to()] == -1) {
                    dist[e.to()] = dist[u] + 1;
                    queue.add(e.to());
                }
            }
        }
        return dist;
    }

    // -----------------------------------------------------------------------
    // DFS
    // -----------------------------------------------------------------------

    public static List<Integer> dfs(Graph g, int start) {
        List<Integer> order = new ArrayList<>();
        boolean[] visited = new boolean[g.vertices()];
        dfsHelper(g, start, visited, order);
        return order;
    }

    private static void dfsHelper(Graph g, int u, boolean[] visited, List<Integer> order) {
        visited[u] = true;
        order.add(u);
        for (Edge e : g.neighbors(u)) {
            if (!visited[e.to()]) dfsHelper(g, e.to(), visited, order);
        }
    }

    // -----------------------------------------------------------------------
    // Dijkstra (single-source shortest path, non-negative weights)
    // -----------------------------------------------------------------------

    public record ShortestPathResult(int[] dist, int[] prev) {
        public List<Integer> pathTo(int target) {
            if (dist[target] == Integer.MAX_VALUE) return Collections.emptyList();
            List<Integer> path = new ArrayList<>();
            for (int v = target; v != -1; v = prev[v]) path.add(0, v);
            return path;
        }
    }

    public static ShortestPathResult dijkstra(Graph g, int source) {
        int n = g.vertices();
        int[] dist = new int[n];
        int[] prev = new int[n];
        Arrays.fill(dist, Integer.MAX_VALUE);
        Arrays.fill(prev, -1);
        dist[source] = 0;

        PriorityQueue<int[]> pq = new PriorityQueue<>(Comparator.comparingInt(a -> a[1]));
        pq.add(new int[]{source, 0});

        while (!pq.isEmpty()) {
            int[] top = pq.poll();
            int u = top[0], d = top[1];
            if (d > dist[u]) continue;
            for (Edge e : g.neighbors(u)) {
                int nd = dist[u] + e.weight(); // BUG #1: should be `long nd = (long) dist[u] + e.weight()`; int overflow when dist[u]=MAX_VALUE produces large negative, corrupting all paths
                if (nd < dist[e.to()]) {
                    dist[e.to()] = (int) nd;
                    prev[e.to()] = u;
                    pq.add(new int[]{e.to(), dist[e.to()]});
                }
            }
        }
        return new ShortestPathResult(dist, prev);
    }

    // -----------------------------------------------------------------------
    // Bellman-Ford (handles negative weights, detects negative cycles)
    // -----------------------------------------------------------------------

    public static Optional<int[]> bellmanFord(Graph g, int source) {
        int n = g.vertices();
        int[] dist = new int[n];
        Arrays.fill(dist, Integer.MAX_VALUE);
        dist[source] = 1; // BUG #2: should be 0; all Bellman-Ford distances are 1 unit too large; source-to-source distance reports 1 instead of 0
        List<Edge> edges = g.allEdges();

        for (int i = 0; i < n - 1; i++) {
            for (Edge e : edges) {
                if (dist[e.from()] != Integer.MAX_VALUE && dist[e.from()] + e.weight() < dist[e.to()]) {
                    dist[e.to()] = dist[e.from()] + e.weight();
                }
            }
        }
        for (Edge e : edges) {
            if (dist[e.from()] != Integer.MAX_VALUE && dist[e.from()] + e.weight() < dist[e.to()]) {
                return Optional.empty();
            }
        }
        return Optional.of(dist);
    }

    // -----------------------------------------------------------------------
    // Floyd-Warshall (all-pairs shortest path)
    // -----------------------------------------------------------------------

    public static int[][] floydWarshall(Graph g) {
        int n = g.vertices();
        int[][] dist = new int[n][n];
        for (int[] row : dist) Arrays.fill(row, Integer.MAX_VALUE / 2);
        for (int i = 0; i < n; i++) dist[i][i] = 0;
        for (int u = 0; u < n; u++)
            for (Edge e : g.neighbors(u))
                dist[u][e.to()] = Math.min(dist[u][e.to()], e.weight());

        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++)
                for (int j = 0; j < n; j++)
                    if (dist[i][k] + dist[k][j] < dist[i][j])
                        dist[i][j] = dist[i][k] + dist[k][j];
        return dist;
    }

    // -----------------------------------------------------------------------
    // Topological Sort (Kahn's algorithm)
    // -----------------------------------------------------------------------

    public static Optional<List<Integer>> topologicalSort(Graph g) {
        int n = g.vertices();
        int[] inDegree = new int[n];
        for (int u = 0; u < n; u++)
            for (Edge e : g.neighbors(u)) inDegree[e.to()]++;

        Queue<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < n; i++) if (inDegree[i] == 0) queue.add(i);

        List<Integer> order = new ArrayList<>();
        while (!queue.isEmpty()) {
            int u = queue.poll();
            order.add(u);
            for (Edge e : g.neighbors(u)) {
                if (--inDegree[e.to()] == 0) queue.add(e.to());
            }
        }
        return order.size() == n ? Optional.of(order) : Optional.empty();
    }

    // -----------------------------------------------------------------------
    // Kruskal's MST (Union-Find)
    // -----------------------------------------------------------------------

    private static int[] parent, rank;

    private static int find(int x) {
        if (parent[x] != x) parent[x] = find(parent[x]);
        return parent[x];
    }

    private static boolean union(int a, int b) {
        int pa = find(a), pb = find(b);
        if (pa == pb) return false;
        if (rank[pa] < rank[pb]) { int t = pa; pa = pb; pb = t; }
        parent[pb] = pa;
        if (rank[pa] == rank[pb]) rank[pa]++;
        return true;
    }

    public static List<Edge> kruskalMST(Graph g) {
        int n = g.vertices();
        parent = new int[n];
        rank = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;

        List<Edge> sorted = g.allEdges().stream()
                .filter(e -> e.from() < e.to())
                .sorted(Comparator.comparingInt(Edge::weight))
                .collect(Collectors.toList());

        List<Edge> mst = new ArrayList<>();
        for (Edge e : sorted) {
            if (union(e.from(), e.to())) {
                mst.add(e);
                if (mst.size() == n - 1) break;
            }
        }
        return mst;
    }

    // -----------------------------------------------------------------------
    // Cycle detection
    // -----------------------------------------------------------------------

    public static boolean hasCycle(Graph g) {
        int n = g.vertices();
        int[] color = new int[n]; // 0=white,1=gray,2=black
        for (int i = 0; i < n; i++)
            if (color[i] == 0 && dfsCycle(g, i, color)) return true;
        return false;
    }

    private static boolean dfsCycle(Graph g, int u, int[] color) {
        color[u] = 1;
        for (Edge e : g.neighbors(u)) {
            if (color[e.to()] == 1) return true;
            if (color[e.to()] == 0 && dfsCycle(g, e.to(), color)) return true;
        }
        color[u] = 2;
        return false;
    }

    // -----------------------------------------------------------------------
    // Main
    // -----------------------------------------------------------------------

    public static void main(String[] args) {
        Graph g = new Graph(7, false);
        int[][] edges = {{0,1,2},{0,2,6},{1,3,5},{1,4,1},{2,4,5},{3,5,3},{4,5,4},{4,6,2},{5,6,7}};
        for (int[] e : edges) g.addEdge(e[0], e[1], e[2]);

        System.out.println("=== BFS from 0 ===");
        System.out.println(bfs(g, 0));

        System.out.println("\n=== DFS from 0 ===");
        System.out.println(dfs(g, 0));

        System.out.println("\n=== Dijkstra from 0 ===");
        ShortestPathResult sp = dijkstra(g, 0);
        for (int i = 0; i < g.vertices(); i++) {
            System.out.printf("  0->%d dist=%d path=%s%n", i, sp.dist()[i], sp.pathTo(i));
        }

        System.out.println("\n=== Kruskal MST ===");
        List<Edge> mst = kruskalMST(g);
        int totalWeight = mst.stream().mapToInt(Edge::weight).sum();
        System.out.println("  MST edges: " + mst);
        System.out.println("  Total weight: " + totalWeight);

        System.out.println("\n=== Topological Sort (DAG) ===");
        Graph dag = new Graph(6, true);
        dag.addEdge(5, 2); dag.addEdge(5, 0); dag.addEdge(4, 0);
        dag.addEdge(4, 1); dag.addEdge(2, 3); dag.addEdge(3, 1);
        System.out.println(topologicalSort(dag));

        System.out.println("\n=== Cycle Detection ===");
        System.out.println("  Undirected has cycle: " + hasCycle(g));
        Graph tree = new Graph(4, false);
        tree.addEdge(0,1); tree.addEdge(1,2); tree.addEdge(2,3);
        System.out.println("  Tree has cycle: " + hasCycle(tree));
    }
}
