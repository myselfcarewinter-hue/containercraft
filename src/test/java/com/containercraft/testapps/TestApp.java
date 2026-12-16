package com.containercraft.testapps;

/**
 * A tiny program that tests launch as a <em>real child process</em>. Using Java (rather than
 * a shell script) means the tests run the same way on Linux, macOS and Windows.
 *
 * <pre>
 *   echo                  prints "hello-stdout" to stdout and "hello-stderr" to stderr, exits 0
 *   exit &lt;code&gt; [ms]    optionally sleeps, then exits with the given code
 *   sleep &lt;ms&gt;           prints "ready", sleeps, exits 0
 *   env &lt;NAME&gt;           prints the value of environment variable NAME
 *   spawn-child &lt;ms&gt;     starts a grandchild "sleep" process, then sleeps itself
 *   serve &lt;port&gt; &lt;ms&gt;    accepts TCP connections for ms, then closes the port and hangs (Phase 3)
 * </pre>
 */
public final class TestApp {

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "echo" -> {
                System.out.println("hello-stdout");
                System.err.println("hello-stderr");
            }
            case "exit" -> {
                if (args.length > 2) {
                    Thread.sleep(Long.parseLong(args[2]));
                }
                System.exit(Integer.parseInt(args[1]));
            }
            case "sleep" -> {
                System.out.println("ready");
                System.out.flush();
                Thread.sleep(Long.parseLong(args[1]));
            }
            case "env" -> System.out.println(System.getenv(args[1]));
            case "spawn-child" -> {
                Process child = new ProcessBuilder(JavaCommand.of("sleep", args[1])).start();
                System.out.println("child=" + child.pid());
                System.out.flush();
                Thread.sleep(Long.parseLong(args[1]));
            }
            case "serve" -> {
                // Accepts TCP connections on 127.0.0.1:<port> for <ms>, then closes the port but
                // stays alive: a "hung" server that only a TCP health check can detect.
                int port = Integer.parseInt(args[1]);
                try (java.net.ServerSocket server = new java.net.ServerSocket(port, 50,
                        java.net.InetAddress.getLoopbackAddress())) {
                    Thread acceptor = new Thread(() -> {
                        while (true) {
                            try (java.net.Socket s = server.accept()) {
                                s.getInputStream();
                            } catch (java.io.IOException e) {
                                return;                        // socket closed
                            }
                        }
                    });
                    acceptor.setDaemon(true);
                    acceptor.start();
                    System.out.println("serving " + port);
                    System.out.flush();
                    Thread.sleep(Long.parseLong(args[2]));
                }
                System.out.println("hung");
                System.out.flush();
                Thread.sleep(600_000);
            }
            default -> throw new IllegalArgumentException("unknown mode " + args[0]);
        }
    }
}
