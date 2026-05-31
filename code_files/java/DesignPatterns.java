import java.util.*;
import java.util.function.*;

/**
 * Demonstration of common Gang-of-Four design patterns in Java.
 * Patterns covered: Singleton, Factory, Builder, Observer,
 * Strategy, Decorator, Command, Iterator, Proxy.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [BubbleSort.sort | ~line 163]:
 *   Inner loop condition is `j < n - i` instead of `j < n - i - 1`.
 *   On the first outer pass (i=0), j reaches n-1 and accesses list.get(n),
 *   which throws IndexOutOfBoundsException.
 *   INTER-CONNECTED → GraphAlgorithms.java BUG #1: Dijkstra integer overflow;
 *   if graph results are sorted via BubbleSort for display, the crash surfaces
 *   before the overflow is noticed — both must be fixed for the demo to run.
 *
 * BUG #2 [TextEditor.deleteRange (undo) | ~line 220]:
 *   The undo lambda re-inserts the deleted text at position `end` instead of
 *   `start`. After any subsequent edit the cursor is in the wrong place, so
 *   undo corrupts the buffer rather than restoring it.
 */
public class DesignPatterns {

    // -----------------------------------------------------------------------
    // 1. Singleton — thread-safe via holder idiom
    // -----------------------------------------------------------------------

    public static final class AppConfig {
        private final Map<String, String> properties = new HashMap<>();

        private AppConfig() {
            properties.put("app.name", "DesignPatternsDemo");
            properties.put("app.version", "1.0");
            properties.put("db.pool.size", "10");
        }

        private static final class Holder {
            static final AppConfig INSTANCE = new AppConfig();
        }

        public static AppConfig getInstance() { return Holder.INSTANCE; }

        public String get(String key) { return properties.getOrDefault(key, ""); }
        public void set(String key, String value) { properties.put(key, value); }

        @Override
        public String toString() { return "AppConfig" + properties; }
    }

    // -----------------------------------------------------------------------
    // 2. Factory Method — shape factory
    // -----------------------------------------------------------------------

    public interface Shape {
        double area();
        double perimeter();
        String describe();
    }

    public record Circle(double radius) implements Shape {
        public double area() { return Math.PI * radius * radius; }
        public double perimeter() { return 2 * Math.PI * radius; }
        public String describe() { return String.format("Circle(r=%.2f) area=%.2f", radius, area()); }
    }

    public record Rectangle(double width, double height) implements Shape {
        public double area() { return width * height; }
        public double perimeter() { return 2 * (width + height); }
        public String describe() { return String.format("Rect(%.2fx%.2f) area=%.2f", width, height, area()); }
    }

    public record Triangle(double a, double b, double c) implements Shape {
        public double area() {
            double s = (a + b + c) / 2;
            return Math.sqrt(s * (s-a) * (s-b) * (s-c));
        }
        public double perimeter() { return a + b + c; }
        public String describe() { return String.format("Triangle(%.2f,%.2f,%.2f) area=%.2f", a, b, c, area()); }
    }

    public static class ShapeFactory {
        public static Shape create(String type, double... args) {
            return switch (type.toLowerCase()) {
                case "circle"    -> new Circle(args[0]);
                case "rectangle" -> new Rectangle(args[0], args[1]);
                case "triangle"  -> new Triangle(args[0], args[1], args[2]);
                default -> throw new IllegalArgumentException("Unknown shape: " + type);
            };
        }
    }

    // -----------------------------------------------------------------------
    // 3. Builder — HTTP request builder
    // -----------------------------------------------------------------------

    public static final class HttpRequest {
        private final String method;
        private final String url;
        private final Map<String, String> headers;
        private final String body;
        private final int timeoutMs;

        private HttpRequest(Builder b) {
            this.method = b.method;
            this.url = b.url;
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(b.headers));
            this.body = b.body;
            this.timeoutMs = b.timeoutMs;
        }

        @Override
        public String toString() {
            return String.format("HttpRequest{%s %s headers=%s body=%s timeout=%dms}",
                    method, url, headers, body, timeoutMs);
        }

        public static class Builder {
            private String method = "GET";
            private final String url;
            private final Map<String, String> headers = new LinkedHashMap<>();
            private String body;
            private int timeoutMs = 5000;

            public Builder(String url) { this.url = url; }

            public Builder method(String method) { this.method = method; return this; }
            public Builder header(String key, String value) { headers.put(key, value); return this; }
            public Builder bearerToken(String token) { return header("Authorization", "Bearer " + token); }
            public Builder json() { return header("Content-Type", "application/json").header("Accept", "application/json"); }
            public Builder body(String body) { this.body = body; return this; }
            public Builder timeout(int ms) { this.timeoutMs = ms; return this; }
            public HttpRequest build() { return new HttpRequest(this); }
        }
    }

    // -----------------------------------------------------------------------
    // 4. Observer — event bus
    // -----------------------------------------------------------------------

    public interface EventListener<T> {
        void onEvent(T event);
    }

    public static class EventBus {
        private final Map<String, List<EventListener<?>>> listeners = new HashMap<>();

        public <T> void subscribe(String event, EventListener<T> listener) {
            listeners.computeIfAbsent(event, k -> new ArrayList<>()).add(listener);
        }

        @SuppressWarnings("unchecked")
        public <T> void publish(String event, T data) {
            List<EventListener<?>> subs = listeners.getOrDefault(event, Collections.emptyList());
            for (EventListener<?> l : subs) {
                ((EventListener<T>) l).onEvent(data);
            }
        }

        public void unsubscribeAll(String event) { listeners.remove(event); }
    }

    // -----------------------------------------------------------------------
    // 5. Strategy — sorting strategies
    // -----------------------------------------------------------------------

    @FunctionalInterface
    public interface SortStrategy<T> {
        void sort(List<T> list, Comparator<T> comparator);
    }

    public static class BubbleSort<T> implements SortStrategy<T> {
        @Override
        public void sort(List<T> list, Comparator<T> comparator) {
            int n = list.size();
            for (int i = 0; i < n - 1; i++) {
                for (int j = 0; j < n - i; j++) { // BUG #1: should be `n - i - 1`; accesses list.get(j+1) when j=n-i-1 → IndexOutOfBoundsException on first pass
                    if (comparator.compare(list.get(j), list.get(j + 1)) > 0) {
                        T tmp = list.get(j);
                        list.set(j, list.get(j + 1));
                        list.set(j + 1, tmp);
                    }
                }
            }
        }
    }

    public static class Sorter<T> {
        private SortStrategy<T> strategy;

        public Sorter(SortStrategy<T> strategy) { this.strategy = strategy; }
        public void setStrategy(SortStrategy<T> strategy) { this.strategy = strategy; }

        public void sort(List<T> list, Comparator<T> comparator) {
            strategy.sort(list, comparator);
        }
    }

    // -----------------------------------------------------------------------
    // 6. Decorator — text formatters
    // -----------------------------------------------------------------------

    public interface TextFormatter {
        String format(String text);
    }

    public static class PlainText implements TextFormatter {
        public String format(String text) { return text; }
    }

    public static abstract class TextDecorator implements TextFormatter {
        protected final TextFormatter inner;
        public TextDecorator(TextFormatter inner) { this.inner = inner; }
    }

    public static class UpperCaseDecorator extends TextDecorator {
        public UpperCaseDecorator(TextFormatter inner) { super(inner); }
        public String format(String text) { return inner.format(text).toUpperCase(); }
    }

    public static class TrimDecorator extends TextDecorator {
        public TrimDecorator(TextFormatter inner) { super(inner); }
        public String format(String text) { return inner.format(text).trim(); }
    }

    public static class WrapDecorator extends TextDecorator {
        private final String prefix, suffix;
        public WrapDecorator(TextFormatter inner, String prefix, String suffix) {
            super(inner);
            this.prefix = prefix;
            this.suffix = suffix;
        }
        public String format(String text) { return prefix + inner.format(text) + suffix; }
    }

    // -----------------------------------------------------------------------
    // 7. Command — undo/redo text editor
    // -----------------------------------------------------------------------

    public interface Command {
        void execute();
        void undo();
    }

    public static class TextEditor {
        private final StringBuilder buffer = new StringBuilder();
        private final Deque<Command> history = new ArrayDeque<>();
        private final Deque<Command> redoStack = new ArrayDeque<>();

        public void execute(Command cmd) {
            cmd.execute();
            history.push(cmd);
            redoStack.clear();
        }

        public void undo() {
            if (!history.isEmpty()) {
                Command cmd = history.pop();
                cmd.undo();
                redoStack.push(cmd);
            }
        }

        public void redo() {
            if (!redoStack.isEmpty()) {
                Command cmd = redoStack.pop();
                cmd.execute();
                history.push(cmd);
            }
        }

        public Command insertAt(int pos, String text) {
            return new Command() {
                public void execute() { buffer.insert(pos, text); }
                public void undo() { buffer.delete(pos, pos + text.length()); }
            };
        }

        public Command deleteRange(int start, int end) {
            final String[] deleted = new String[1];
            return new Command() {
                public void execute() {
                    deleted[0] = buffer.substring(start, end);
                    buffer.delete(start, end);
                }
                public void undo() { buffer.insert(end, deleted[0]); } // BUG #2: inserts at `end` instead of `start`; buffer is corrupted instead of restored
            };
        }

        public String getText() { return buffer.toString(); }
    }

    // -----------------------------------------------------------------------
    // 8. Proxy — lazy-loading image
    // -----------------------------------------------------------------------

    public interface Image {
        void render();
        String getPath();
    }

    public static class RealImage implements Image {
        private final String path;
        private final byte[] data;

        public RealImage(String path) {
            this.path = path;
            System.out.println("  [RealImage] Loading image from disk: " + path);
            this.data = new byte[1024]; // simulated
        }

        public void render() { System.out.println("  [RealImage] Rendering " + path + " (" + data.length + " bytes)"); }
        public String getPath() { return path; }
    }

    public static class LazyImageProxy implements Image {
        private final String path;
        private RealImage realImage;

        public LazyImageProxy(String path) { this.path = path; }

        public void render() {
            if (realImage == null) realImage = new RealImage(path);
            realImage.render();
        }

        public String getPath() { return path; }
    }

    // -----------------------------------------------------------------------
    // Main demo
    // -----------------------------------------------------------------------

    public static void main(String[] args) {
        System.out.println("=== 1. Singleton ===");
        AppConfig cfg = AppConfig.getInstance();
        System.out.println(cfg.get("app.name") + " v" + cfg.get("app.version"));

        System.out.println("\n=== 2. Factory ===");
        List.of(
            ShapeFactory.create("circle", 5.0),
            ShapeFactory.create("rectangle", 4.0, 6.0),
            ShapeFactory.create("triangle", 3.0, 4.0, 5.0)
        ).forEach(s -> System.out.println("  " + s.describe()));

        System.out.println("\n=== 3. Builder ===");
        HttpRequest req = new HttpRequest.Builder("https://api.example.com/data")
                .method("POST").json()
                .bearerToken("secret-token")
                .body("{\"key\":\"value\"}")
                .timeout(3000)
                .build();
        System.out.println("  " + req);

        System.out.println("\n=== 4. Observer ===");
        EventBus bus = new EventBus();
        bus.subscribe("login", (String user) -> System.out.println("  Audit: user logged in: " + user));
        bus.subscribe("login", (String user) -> System.out.println("  Email: welcome back, " + user));
        bus.publish("login", "alice");

        System.out.println("\n=== 5. Strategy ===");
        List<Integer> nums = new ArrayList<>(List.of(5, 2, 8, 1, 9, 3));
        Sorter<Integer> sorter = new Sorter<>(new BubbleSort<>());
        sorter.sort(nums, Integer::compareTo);
        System.out.println("  BubbleSort: " + nums);
        sorter.setStrategy(List::sort);
        List<Integer> nums2 = new ArrayList<>(List.of(5, 2, 8, 1, 9, 3));
        sorter.sort(nums2, Comparator.reverseOrder());
        System.out.println("  Built-in reverse: " + nums2);

        System.out.println("\n=== 6. Decorator ===");
        TextFormatter fmt = new WrapDecorator(
                new UpperCaseDecorator(new TrimDecorator(new PlainText())), "[", "]");
        System.out.println("  " + fmt.format("  hello world  "));

        System.out.println("\n=== 7. Command ===");
        TextEditor editor = new TextEditor();
        editor.execute(editor.insertAt(0, "Hello, World!"));
        System.out.println("  After insert: " + editor.getText());
        editor.execute(editor.deleteRange(7, 12));
        System.out.println("  After delete: " + editor.getText());
        editor.undo();
        System.out.println("  After undo  : " + editor.getText());
        editor.redo();
        System.out.println("  After redo  : " + editor.getText());

        System.out.println("\n=== 8. Proxy ===");
        List<Image> gallery = List.of(
                new LazyImageProxy("photo1.jpg"),
                new LazyImageProxy("photo2.jpg"),
                new LazyImageProxy("photo3.jpg")
        );
        System.out.println("  Gallery created (no loading yet)");
        gallery.get(0).render();
        gallery.get(0).render();
    }
}
