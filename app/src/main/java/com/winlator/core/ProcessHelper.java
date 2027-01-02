package com.winlator.core;

import android.os.Process;
import android.util.Log;

import com.winlator.core.envvars.EnvVarRedaction;

import app.gamenative.BuildConfig;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public abstract class ProcessHelper {
    public static final boolean PRINT_DEBUG = true; // FIXME change to false
    private static final ArrayList<Callback<String>> debugCallbacks = new ArrayList<>();
    private static final byte SIGCONT = 18;
    private static final byte SIGSTOP = 19;
    private static final byte SIGTERM = 15;
    private static final byte SIGKILL = 9;

    /** Set true when a pause sweep is in progress; cleared by resumeAllWineProcesses() so the
     *  background verification thread does not re-stop processes that were already resumed. */
    private static volatile boolean pauseActive = false;
    private static final Object pauseSignalLock = new Object();

    public static void suspendProcess(int pid) {
        Process.sendSignal(pid, SIGSTOP);
    }

    public static void resumeProcess(int pid) {
        Process.sendSignal(pid, SIGCONT);
    }

    public static void terminateProcess(int pid) {
        Process.sendSignal(pid, SIGTERM);
//        Log.d("ProcessHelper", "Process terminated with pid: " + pid);
    }

    public static void killProcess(int pid) {
        Process.sendSignal(pid, SIGKILL);
    }

    /**
     * wineserver keeps the registry in memory and writes it to disk only on a clean exit or on
     * SIGTERM, so it has to be asked to exit before the session's processes are SIGKILLed.
     */
    public static void flushWineRegistry(List<ProcessInfo> processes, long timeoutMs) {
        List<Integer> pids = new ArrayList<>();
        for (ProcessInfo info : processes) {
            if (info.name != null && info.name.contains("wineserver")) {
                terminateProcess(info.pid);
                pids.add(info.pid);
            }
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        for (int pid : pids) {
            while (isRunning(pid) && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (isRunning(pid)) Log.w("ProcessHelper", "wineserver " + pid + " still running after SIGTERM");
        }
    }

    private static boolean isRunning(int pid) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/" + pid + "/stat")))) {
            String stat = reader.readLine();
            if (stat == null) return false;
            int end = stat.lastIndexOf(')');
            return end < 0 || end + 2 >= stat.length() || stat.charAt(end + 2) != 'Z';
        } catch (IOException e) {
            return false;
        }
    }

    public static void terminateAllWineProcesses() {
        for (String process : listRunningWineProcesses()) {
            terminateProcess(Integer.parseInt(process));
        }
    }

    public static void killAllWineProcesses() {
        for (String process : listRunningWineProcesses()) {
            killProcess(Integer.parseInt(process));
        }
    }

    public static void hardKillStaleWineProcesses() throws InterruptedException {
        long deadlineMs = System.currentTimeMillis() + 5000;
        List<String> stalePids = listRunningWineProcesses();

        if (stalePids.isEmpty()) {
            return;
        }

        Log.w("ProcessHelper", String.format(
            "Found %d stale Wine process(es) before launch; hard-killing: %s",
            stalePids.size(), String.join(", ", stalePids)));

        killAllWineProcesses();

        List<String> remaining;
        do {
            Thread.sleep(100);
            remaining = listRunningWineProcesses();
        } while (!remaining.isEmpty() && System.currentTimeMillis() < deadlineMs);

        if (!remaining.isEmpty()) {
            Log.w("ProcessHelper", String.format(
                "Wine processes still present after hard-kill: %s",
                String.join(", ", remaining)));
            throw new IllegalStateException(
                "Wine processes still present after hard-kill attempt: " + String.join(", ", remaining));
        }
    }

    public static void pauseAllWineProcesses() {
        pauseActive = true;
        final List<String> pids = listRunningWineProcesses();
        final Set<String> pidSet = new HashSet<>(pids); // O(1) lookup in second sweep

        // Send SIGSTOP immediately on the calling thread so processes stop as fast as possible.
        for (String pid : pids) {
            suspendProcess(Integer.parseInt(pid));
        }

        // Verify + retry on a background thread — never block the caller (may be the main thread).
        //noinspection resource — shutdown() is called after execute(); try-with-resources not available on Android Java 8
        ExecutorService verifier = Executors.newSingleThreadExecutor();
        verifier.execute(() -> {
            // Give the kernel 50 ms to deliver SIGSTOP before reading /proc status.
            try { Thread.sleep(50); } catch (InterruptedException ignored) {}

            // Bail out if resumeAllWineProcesses() was called before we woke up.
            if (!pauseActive) return;

            // Retry any process whose signal was silently dropped (e.g. SELinux deny).
            for (String pid : pids) {
                synchronized (pauseSignalLock) {
                    if (!pauseActive) return;
                    int parsedPid = Integer.parseInt(pid);
                    if (!isProcessStopped(parsedPid)) {
                        suspendProcess(parsedPid);
                    }
                }
            }

            // Second sweep: stop any Wine processes that spawned after the first scan.
            for (String pid : listRunningWineProcesses()) {
                synchronized (pauseSignalLock) {
                    if (!pauseActive) return;
                    if (!pidSet.contains(pid)) {
                        suspendProcess(Integer.parseInt(pid));
                    }
                }
            }
        });
        verifier.shutdown(); // no new tasks; existing task runs to completion
    }

    private static boolean isProcessStopped(int pid) {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream("/proc/" + pid + "/status")))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("State:")) {
                    // Extract the single state character after "State:" and optional whitespace.
                    // 'T' = stopped (SIGSTOP), 't' = tracing stop — both mean suspended.
                    String trimmed = line.substring("State:".length()).trim();
                    char state = trimmed.isEmpty() ? 0 : trimmed.charAt(0);
                    return state == 'T' || state == 't';
                }
            }
        } catch (FileNotFoundException ignored) {
            // Process already gone — counts as stopped.
        } catch (IOException ignored) {
            // Unreadable status (unlikely for same-UID process) — assume not stopped so retry fires.
            return false;
        }
        return true;
    }

    public static void resumeAllWineProcesses() {
        // Clear the flag and send SIGCONT atomically with the pause-signal lock so the
        // background verifier thread cannot re-stop a process after we send SIGCONT.
        synchronized (pauseSignalLock) {
            pauseActive = false;
            for (String process : listRunningWineProcesses()) {
                resumeProcess(Integer.parseInt(process));
            }
        }
    }

    public static int exec(String command) {
        return exec(command, null);
    }

    public static int exec(String command, String[] envp) {
        return exec(command, envp, null);
    }

    public static int exec(String command, String[] envp, File workingDir) {
        return exec(command, envp, workingDir, null);
    }

    // Execute the command and capture its output.
    // Use ProcessBuilder to merge stderr into stdout
    // Deadlock-safe strategy:
    //   includeStderr=true  - redirectErrorStream(true): stderr merged into stdout at the OS
    //                         level, single pipe, zero deadlock risk.
    //   includeStderr=false - streams are kept separate; a daemon thread drains and discards
    //                         stderr concurrently so the 64 KB pipe buffer never fills while
    //                         the main thread reads stdout. This keeps stdout clean for callers
    //                         such as SteamTokenLogin
    public static String execWithOutput(String command, String[] envp, File workingDir, boolean includeStderr) {
        return execWithOutput(command, envp, workingDir, includeStderr, -1);
    }

    public static String execWithOutput(String command, String[] envp, File workingDir, boolean includeStderr, int timeoutSeconds) {
        return execWithOutput(command, envp, workingDir, includeStderr, timeoutSeconds, null);
    }

    // onLine gets every stdout and stderr line as it arrives, on the reader threads.
    public static String execWithOutput(String command, String[] envp, File workingDir, boolean includeStderr, int timeoutSeconds, Callback<String> onLine) {
        StringBuilder output = new StringBuilder();
        final StringBuilder stdoutBuf = new StringBuilder();
        final StringBuilder stderrBuf = new StringBuilder();
        Thread stdoutDrainer = null;
        Thread stderrDrainer = null;
        try {
            if (BuildConfig.MODERN_ANDROID) command = "/system/bin/linker64 " + command;

            if (BuildConfig.DEBUG) {
                Log.d("ProcessHelper", "Executing with output: " + Arrays.toString(splitCommand(command)) + ", " + EnvVarRedaction.redact(envp) + ", " + workingDir);
            }

            ProcessBuilder pb = new ProcessBuilder(splitCommand(command));
            Map<String, String> env = pb.environment();
            env.clear();
            if (envp != null) {
                for (String kv : envp) {
                    int eq = kv.indexOf('=');
                    if (eq > 0) env.put(kv.substring(0, eq), kv.substring(eq + 1));
                }
            }
            if (workingDir != null) pb.directory(workingDir);

            java.lang.Process process = pb.start();

            final InputStream stdoutStream = process.getInputStream();
            stdoutDrainer = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(stdoutStream))) {
                    String l;
                    while ((l = r.readLine()) != null) {
                        stdoutBuf.append(l).append("\n");
                        if (onLine != null) onLine.call(l);
                    }
                } catch (IOException ignored) {}
            }, "stdout-drainer");
            stdoutDrainer.setDaemon(true);
            stdoutDrainer.start();

            final InputStream stderrStream = process.getErrorStream();
            stderrDrainer = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(stderrStream))) {
                    String l;
                    while ((l = r.readLine()) != null) {
                        if (includeStderr) stderrBuf.append(l).append("\n");
                        if (onLine != null) onLine.call(l);
                    }
                } catch (IOException ignored) {}
            }, "stderr-drainer");
            stderrDrainer.setDaemon(true);
            stderrDrainer.start();

            if (timeoutSeconds > 0) {
                boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    try {
                        process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    output.append("Error: Process timeout after ").append(timeoutSeconds).append(" seconds");
                }
            } else {
                process.waitFor();
            }

            try { stdoutStream.close(); } catch (IOException ignored) {}
            try { stderrStream.close(); } catch (IOException ignored) {}

            stdoutDrainer.join(5_000);
            if (stdoutDrainer.isAlive()) {
                stdoutDrainer.interrupt();
            }

            stderrDrainer.join(5_000);
            if (stderrDrainer.isAlive()) {
                stderrDrainer.interrupt();
            }

            output.append(stdoutBuf);
            if (includeStderr) output.append(stderrBuf);
        } catch (Exception e) {
            output.append("Error: ").append(e.getMessage());
        }

        return output.toString().trim();
    }

    public static class ProcessInfo {
        public final int pid;
        public final int ppid;
        public final String name;
        public final long rssBytes;

        public ProcessInfo(int pid, int ppid, String name) {
            this(pid, ppid, name, 0L);
        }

        public ProcessInfo(int pid, int ppid, String name, long rssBytes) {
            this.pid = pid;
            this.ppid = ppid;
            this.name = name;
            this.rssBytes = rssBytes;
        }
    }

    public static int exec(String command, String[] envp, File workingDir, Callback<Integer> terminationCallback) {
        int pid = -1;
        java.lang.Process process = null;
        try {
            if (BuildConfig.MODERN_ANDROID) command = "/system/bin/linker64 " + command;

            if (BuildConfig.DEBUG) {
                Log.d("ProcessHelper", "Executing: " + Arrays.toString(splitCommand(command)) + ", " + EnvVarRedaction.redact(envp) + ", " + workingDir);
            }

            process = Runtime.getRuntime().exec(splitCommand(command), envp, workingDir);

            pid = pidOf(process);

            if (!debugCallbacks.isEmpty()) {
                createDebugThread(process.getInputStream());
                createDebugThread(process.getErrorStream());
            }
//            Uncomment the following lines to see logs from wine
//            createDebugThread(process.getInputStream(), "STDOUT", pid);
//            createDebugThread(process.getErrorStream(), "STDERR", pid);

            if (terminationCallback != null) createWaitForThread(process, terminationCallback);
        }
        catch (Exception e) {
            Log.e("ProcessHelper", "Failed to execute command: " + e);
            if (process != null) process.destroyForcibly();
            if (terminationCallback != null) terminationCallback.call(-1);
        }
        return pid;
    }

    public static int pidOf(java.lang.Process process) throws ReflectiveOperationException {
        try {
            Object pid = java.lang.Process.class.getMethod("pid").invoke(process);
            return Math.toIntExact(((Number) pid).longValue());
        } catch (NoSuchMethodException e) {
            Field pidField = process.getClass().getDeclaredField("pid");
            pidField.setAccessible(true);
            return pidField.getInt(process);
        }
    }

    public static java.lang.Process startProcess(String command, String[] envp, File workingDir) {
        try {
            if (BuildConfig.MODERN_ANDROID) command = "/system/bin/linker64 " + command;

            if (BuildConfig.DEBUG) {
                Log.d("ProcessHelper", "Executing: " + Arrays.toString(splitCommand(command)) + ", " + EnvVarRedaction.redact(envp) + ", " + workingDir);
            }

            java.lang.Process process = Runtime.getRuntime().exec(splitCommand(command), envp, workingDir);
            if (!debugCallbacks.isEmpty()) {
                createDebugThread(process.getInputStream());
                createDebugThread(process.getErrorStream());
            }

            return process;
        } catch (Exception e) {
            Log.e("ProcessHelper", "Failed to execute command: " + e);
            return null;
        }
    }

    public static List<ProcessInfo> listSubProcesses() {
        List<ProcessInfo> processes = new ArrayList<>();
        String myUser = null;

        try {
            java.lang.Process idProcess = Runtime.getRuntime().exec("id");
            try (
                InputStreamReader isr = new InputStreamReader(idProcess.getInputStream());
                BufferedReader idReader = new BufferedReader(isr);
            ) {
                String idOutput = idReader.readLine();
                if (idOutput != null) {
                    int startIndex = idOutput.indexOf('(');
                    int endIndex = idOutput.indexOf(')', startIndex + 1);
                    if (startIndex != -1 && endIndex != -1) {
                        myUser = idOutput.substring(startIndex + 1, endIndex);
                    }
                }
            }
        } catch (IOException e) {
            Log.e("ProcessHelper", "Failed to retrieve user id in order to list processes: " + e);
            return processes;
        }

        if (myUser == null) return processes;

        try {
            java.lang.Process process = Runtime.getRuntime().exec("ps -A -o USER,PID,PPID,VSZ,RSS,WCHAN,ADDR,S,NAME");
            try (
                InputStreamReader isr = new InputStreamReader(process.getInputStream());
                BufferedReader reader = new BufferedReader(isr);
            ) {
                String line;
                reader.readLine();

                while ((line = reader.readLine()) != null) {
                    String[] parts = line.trim().split("\\s+", 9);
                    if (parts.length >= 9) {
                        String user = parts[0];
                        int pid = Integer.parseInt(parts[1]);
                        int ppid = Integer.parseInt(parts[2]);
                        long rssKb = Long.parseLong(parts[4]);
                        String processName = parts[8];

                        if (user.equals(myUser) && pid != Process.myPid()) {
                            ProcessInfo info = new ProcessInfo(pid, ppid, processName, rssKb * 1024L);
                            processes.add(info);
                        }
                    }
                }
            }
        } catch (IOException e) {
            Log.e("ProcessHelper", "Failed to list processes: " + e);
        }

        return processes;
    }

    private static void createDebugThread(final InputStream inputStream) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (PRINT_DEBUG) System.out.println(line);
                    synchronized (debugCallbacks) {
                        if (!debugCallbacks.isEmpty()) {
                            for (Callback<String> callback : debugCallbacks) callback.call(line);
                        }
                    }
                }
            }
            catch (java.io.InterruptedIOException e) {
                // Expected when process.destroy() is called - silently ignore
            }
            catch (IOException e) {
                Log.e("ProcessHelper", "Error on debug thread: " + e);
            }
        });
    }

    private static void createDebugThread(final InputStream inputStream, final String streamType, final int pid) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    // Always log to debug log
                    if (streamType != null && pid != -1) {
                        Log.d("ProcessOutput", "[PID:" + pid + "][" + streamType + "] " + line);
                    } else {
                        // Always log even if streamType/pid not provided
                        Log.d("ProcessOutput", line);
                    }

                    if (PRINT_DEBUG) System.out.println(line);
                    synchronized (debugCallbacks) {
                        if (!debugCallbacks.isEmpty()) {
                            for (Callback<String> callback : debugCallbacks) callback.call(line);
                        }
                    }
                }
            }
            catch (IOException e) {}
        });
    }


    private static void createWaitForThread(java.lang.Process process, final Callback<Integer> terminationCallback) {
        Executors.newSingleThreadExecutor().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    int status = process.waitFor();
                    terminationCallback.call(status);
                }
                catch (InterruptedException e) {
                    Log.e("ProcessHelper", "Error waiting for process termination", e);
                }
            }
        });
    }

    public static void removeAllDebugCallbacks() {
        synchronized (debugCallbacks) {
            debugCallbacks.clear();
        }
    }

    public static void addDebugCallback(Callback<String> callback) {
        synchronized (debugCallbacks) {
            if (!debugCallbacks.contains(callback)) debugCallbacks.add(callback);
        }
    }

    public static void removeDebugCallback(Callback<String> callback) {
        synchronized (debugCallbacks) {
            debugCallbacks.remove(callback);
        }
    }

    public static String[] splitCommand(String command) {
        ArrayList<String> result = new ArrayList<>();
        boolean startedQuotes = false;
        String value = "";
        char currChar, nextChar;
        for (int i = 0, count = command.length(); i < count; i++) {
            currChar = command.charAt(i);
            char quoteChar = '"';

            if (startedQuotes) {
                if (currChar == quoteChar) {
                    startedQuotes = false;
                    if (!value.isEmpty()) {
                        value += quoteChar;
                        result.add(value);
                        value = "";
                    }
                }
                else value += currChar;
            }
            else if (currChar == '"' || currChar == '\'') {
                if (currChar == '\'') quoteChar = '\'';
                startedQuotes = true;
                value += quoteChar;
            }
            else {
                nextChar = i < count-1 ? command.charAt(i+1) : '\0';
                if (currChar == ' ' || (currChar == '\\' && nextChar == ' ')) {
                    if (currChar == '\\') {
                        value += ' ';
                        i++;
                    }
                    else if (!value.isEmpty()) {
                        result.add(value);
                        value = "";
                    }
                }
                else {
                    value += currChar;
                    if (i == count-1) {
                        result.add(value);
                        value = "";
                    }
                }
            }
        }

        return result.toArray(new String[0]);
    }

    public static String getAffinityMaskAsHexString(String cpuList) {
        String[] values = cpuList.split(",");
        int affinityMask = 0;
        for (String value : values) {
            byte index = Byte.parseByte(value);
            affinityMask |= (int)Math.pow(2, index);
        }
        return Integer.toHexString(affinityMask);
    }

    public static int getAffinityMask(String cpuList) {
        if (cpuList == null || cpuList.isEmpty()) return 0;
        String[] values = cpuList.split(",");
        int affinityMask = 0;
        for (String value : values) {
            byte index = Byte.parseByte(value);
            affinityMask |= (int)Math.pow(2, index);
        }
        return affinityMask;
    }

    public static int getAffinityMask(boolean[] cpuList) {
        int affinityMask = 0;
        for (int i = 0; i < cpuList.length; i++) {
            if (cpuList[i]) affinityMask |= (int)Math.pow(2, i);
        }
        return affinityMask;
    }

    public static int getAffinityMask(int from, int to) {
        int affinityMask = 0;
        for (int i = from; i < to; i++) affinityMask |= (int)Math.pow(2, i);
        return affinityMask;
    }

    /** True while a wineserver is serving a prefix; a `wineserver -k` / `-w` client does not count. */
    public static boolean isWineServerRunning() {
        String[] pids = new File("/proc").list((dir, name) -> name.matches("[0-9]+"));
        if (pids == null) return false;
        for (String pid : pids) {
            String cmdline;
            try (FileInputStream in = new FileInputStream("/proc/" + pid + "/cmdline")) {
                byte[] buffer = new byte[1024];
                int read = in.read(buffer);
                if (read <= 0) continue;
                cmdline = new String(buffer, 0, read);
            }
            catch (IOException e) {
                continue;
            }
            if (isWineServerCmdline(cmdline.split("\0"))) return true;
        }
        return false;
    }

    static boolean isWineServerCmdline(String[] args) {
        boolean server = false;
        for (String arg : args) {
            if (arg.equals("wineserver") || arg.endsWith("/wineserver")) server = true;
            else if (server && (arg.equals("-k") || arg.equals("-w"))) return false;
        }
        return server;
    }

    public static ArrayList<String> listRunningWineProcesses(){
        File proc = new File("/proc");
        String[] filters = {"wine", "exe"};
        String[] allPids;
        ArrayList<String> filteredPids = new ArrayList<String>();
        List<String> filterList = Arrays.asList(filters);
        allPids = proc.list(new FilenameFilter(){
            public boolean accept(File proc, String filename){
                return new File(proc, filename).isDirectory() && filename.matches("[0-9]+");
            }
        });

        String procFile = "/cmdline";
        for (int index = 0; index < allPids.length; index++){
            String data = "";
            try (
                FileInputStream fr = new FileInputStream(proc + "/" + allPids[index] + procFile);
                BufferedReader br = new BufferedReader(new InputStreamReader(fr));
            ) {
                String line = br.readLine();
                if (line != null) data = line;
            }
            catch (IOException e) {}
            for (String filter : filterList) {
                if (data.contains(filter))
                    filteredPids.add(allPids[index]);
            }
        }
        return filteredPids;
    }
}
