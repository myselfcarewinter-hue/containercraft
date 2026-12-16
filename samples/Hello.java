// Sample workload in Java. Java 11+ can run a single source file directly:
//   java samples/Hello.java
public class Hello {
    public static void main(String[] args) throws InterruptedException {
        System.out.println("Hello from a Java workload, pid=" + ProcessHandle.current().pid());
        Thread.sleep(1000);
        System.out.println("Hello.java finished cleanly");
    }
}
