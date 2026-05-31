import java.util.*;
import java.util.stream.*;

/**
 * Student grade management system: courses, enrollments, GPA calculation,
 * transcripts, and ranking.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [Enrollment.getGradePoints | ~line 96]:
 *   Returns `gradeToPoints(grade)` without multiplying by `course.getCredits()`.
 *   GPA is computed as an unweighted average of letter-grade points rather than
 *   a credit-weighted average — a 1-credit elective counts the same as a
 *   4-credit core course.
 *   INTER-CONNECTED → GraphAlgorithms.java BUG #2: Bellman-Ford initialises
 *   dist[source] = 1 instead of 0; if this result is used to assign weighted
 *   "path credits" to curriculum prerequisites, all path lengths are off by 1.
 *
 * BUG #2 [Department.getTopStudents | ~line 193]:
 *   Comparator sorts in ASCENDING order (lowest GPA first). `limit(n)` then
 *   returns the n worst students, not the top-n students.
 */
public class StudentManagement {

    // -----------------------------------------------------------------------
    // Grade helpers
    // -----------------------------------------------------------------------

    public static double gradeToPoints(char letter) {
        return switch (letter) {
            case 'A' -> 4.0;
            case 'B' -> 3.0;
            case 'C' -> 2.0;
            case 'D' -> 1.0;
            default -> 0.0;
        };
    }

    public static char scoreToGrade(double score) {
        if (score >= 90) return 'A';
        if (score >= 80) return 'B';
        if (score >= 70) return 'C';
        if (score >= 60) return 'D';
        return 'F';
    }

    // -----------------------------------------------------------------------
    // Course
    // -----------------------------------------------------------------------

    public static class Course {
        private final String code;
        private final String name;
        private final int credits;
        private final String instructor;
        private final int maxEnrollment;
        private int currentEnrollment;

        public Course(String code, String name, int credits, String instructor, int maxEnrollment) {
            this.code = code;
            this.name = name;
            this.credits = credits;
            this.instructor = instructor;
            this.maxEnrollment = maxEnrollment;
        }

        public boolean hasSpace() { return currentEnrollment < maxEnrollment; }
        public void enroll() { currentEnrollment++; }
        public void unenroll() { if (currentEnrollment > 0) currentEnrollment--; }

        public String getCode() { return code; }
        public String getName() { return name; }
        public int getCredits() { return credits; }
        public String getInstructor() { return instructor; }

        @Override
        public String toString() {
            return String.format("%-8s %-35s %d cr  %-20s (%d/%d enrolled)",
                    code, name, credits, instructor, currentEnrollment, maxEnrollment);
        }
    }

    // -----------------------------------------------------------------------
    // Enrollment / Grade record
    // -----------------------------------------------------------------------

    public static class Enrollment {
        private final Course course;
        private final String semester;
        private Double score;
        private char grade;
        private boolean completed;

        public Enrollment(Course course, String semester) {
            this.course = course;
            this.semester = semester;
            this.completed = false;
        }

        public void submitGrade(double score) {
            this.score = score;
            this.grade = scoreToGrade(score);
            this.completed = true;
        }

        public Course getCourse() { return course; }
        public String getSemester() { return semester; }
        public Double getScore() { return score; }
        public char getGrade() { return grade; }
        public boolean isCompleted() { return completed; }
        public double getGradePoints() { return completed ? gradeToPoints(grade) : 0; } // BUG #1: missing * course.getCredits(); GPA becomes unweighted average instead of credit-weighted

        @Override
        public String toString() {
            String gradeStr = completed ? String.format("%c (%.1f)", grade, score) : "In Progress";
            return String.format("  %-8s %-35s %d cr  %-15s %s",
                    course.getCode(), course.getName(), course.getCredits(), semester, gradeStr);
        }
    }

    // -----------------------------------------------------------------------
    // Student
    // -----------------------------------------------------------------------

    public static class Student {
        private static int nextId = 10000;

        private final int studentId;
        private final String name;
        private final String major;
        private final int year;
        private final List<Enrollment> enrollments = new ArrayList<>();

        public Student(String name, String major, int year) {
            this.studentId = nextId++;
            this.name = name;
            this.major = major;
            this.year = year;
        }

        public Enrollment enroll(Course course, String semester) {
            boolean alreadyEnrolled = enrollments.stream()
                    .anyMatch(e -> e.getCourse().getCode().equals(course.getCode())
                            && e.getSemester().equals(semester));
            if (alreadyEnrolled) throw new IllegalStateException("Already enrolled in " + course.getCode());
            if (!course.hasSpace()) throw new IllegalStateException("Course " + course.getCode() + " is full");
            course.enroll();
            Enrollment e = new Enrollment(course, semester);
            enrollments.add(e);
            return e;
        }

        public double calculateGPA() {
            List<Enrollment> done = enrollments.stream()
                    .filter(Enrollment::isCompleted).collect(Collectors.toList());
            if (done.isEmpty()) return 0.0;
            double totalPoints = done.stream().mapToDouble(Enrollment::getGradePoints).sum();
            int totalCredits = done.stream().mapToInt(e -> e.getCourse().getCredits()).sum();
            return totalCredits > 0 ? totalPoints / totalCredits : 0.0;
        }

        public int completedCredits() {
            return enrollments.stream()
                    .filter(e -> e.isCompleted() && e.getGrade() != 'F')
                    .mapToInt(e -> e.getCourse().getCredits())
                    .sum();
        }

        public Map<String, Double> semesterGPAs() {
            return enrollments.stream()
                    .filter(Enrollment::isCompleted)
                    .collect(Collectors.groupingBy(
                            Enrollment::getSemester,
                            Collectors.collectingAndThen(
                                    Collectors.toList(),
                                    list -> {
                                        double pts = list.stream().mapToDouble(Enrollment::getGradePoints).sum();
                                        int crs = list.stream().mapToInt(e -> e.getCourse().getCredits()).sum();
                                        return crs > 0 ? pts / crs : 0.0;
                                    }
                            )
                    ));
        }

        public void printTranscript() {
            System.out.println("\n" + "=".repeat(70));
            System.out.printf("TRANSCRIPT | ID: %d | %s | Major: %s | Year: %d%n",
                    studentId, name, major, year);
            System.out.printf("Cumulative GPA: %.2f | Credits Completed: %d%n",
                    calculateGPA(), completedCredits());
            System.out.println("-".repeat(70));
            Map<String, List<Enrollment>> bySemester = enrollments.stream()
                    .collect(Collectors.groupingBy(Enrollment::getSemester));
            bySemester.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> {
                        System.out.println("  Semester: " + entry.getKey());
                        entry.getValue().forEach(System.out::println);
                    });
            System.out.println("=".repeat(70));
        }

        public int getStudentId() { return studentId; }
        public String getName() { return name; }
        public String getMajor() { return major; }
        public double getGPA() { return calculateGPA(); }
    }

    // -----------------------------------------------------------------------
    // Department
    // -----------------------------------------------------------------------

    public static class Department {
        private final String name;
        private final Map<String, Course> courses = new LinkedHashMap<>();
        private final List<Student> students = new ArrayList<>();

        public Department(String name) { this.name = name; }

        public Course addCourse(Course course) {
            courses.put(course.getCode(), course);
            return course;
        }

        public Course getCourse(String code) {
            Course c = courses.get(code);
            if (c == null) throw new NoSuchElementException("Course not found: " + code);
            return c;
        }

        public Student addStudent(Student student) {
            students.add(student);
            return student;
        }

        public List<Student> getTopStudents(int n) {
            return students.stream()
                    .sorted(Comparator.comparingDouble(Student::getGPA)) // BUG #2: missing .reversed(); returns bottom-n students instead of top-n
                    .limit(n)
                    .collect(Collectors.toList());
        }

        public Map<String, LongSummaryStatistics> enrollmentByMajor() {
            return students.stream()
                    .collect(Collectors.groupingBy(Student::getMajor,
                            Collectors.summarizingLong(s -> 1L)));
        }

        public void printHonorsRoll(double minGpa) {
            System.out.println("\nHONORS ROLL (GPA >= " + minGpa + "):");
            students.stream()
                    .filter(s -> s.getGPA() >= minGpa)
                    .sorted(Comparator.comparingDouble(Student::getGPA).reversed())
                    .forEach(s -> System.out.printf("  %5d  %-25s  %-20s  GPA: %.2f%n",
                            s.getStudentId(), s.getName(), s.getMajor(), s.getGPA()));
        }
    }

    // -----------------------------------------------------------------------
    // Main
    // -----------------------------------------------------------------------

    public static void main(String[] args) {
        Department cs = new Department("Computer Science");

        Course algo  = cs.addCourse(new Course("CS301", "Algorithms & Data Structures", 4, "Dr. Smith", 40));
        Course os    = cs.addCourse(new Course("CS302", "Operating Systems", 3, "Dr. Patel", 35));
        Course ml    = cs.addCourse(new Course("CS401", "Machine Learning", 3, "Dr. Kim", 30));
        Course dbms  = cs.addCourse(new Course("CS303", "Database Management Systems", 3, "Dr. Lee", 40));
        Course nets  = cs.addCourse(new Course("CS304", "Computer Networks", 3, "Dr. Brown", 35));

        Random rng = new Random(42);
        String[] names = {"Alice", "Bob", "Charlie", "Diana", "Eve", "Frank", "Grace", "Henry"};
        String[] majors = {"CS", "CS", "CS", "SE", "SE", "AI", "AI", "CS"};

        List<Student> studentList = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            Student s = cs.addStudent(new Student(names[i], majors[i], (i % 4) + 1));
            studentList.add(s);
        }

        Course[] courseArr = {algo, os, ml, dbms, nets};
        String[] semesters = {"2024-Fall", "2025-Spring"};

        for (Student s : studentList) {
            for (String sem : semesters) {
                for (Course c : courseArr) {
                    try {
                        Enrollment e = s.enroll(c, sem);
                        e.submitGrade(60 + rng.nextInt(40));
                    } catch (Exception ignored) {}
                }
            }
        }

        studentList.get(0).printTranscript();

        System.out.println("\nTOP 3 STUDENTS:");
        cs.getTopStudents(3).forEach(s ->
                System.out.printf("  %-25s GPA: %.2f%n", s.getName(), s.getGPA()));

        cs.printHonorsRoll(3.5);
    }
}
