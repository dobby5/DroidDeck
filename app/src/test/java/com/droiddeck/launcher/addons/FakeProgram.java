package com.droiddeck.launcher.addons;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Stands in for a native program in tests: prints its arguments, echoes stdin, then exits or waits to be stopped. */
public final class FakeProgram {
    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "exit";
        for (int i = 1; i < args.length; i++) System.out.println("arg " + args[i]);
        System.out.println("env " + System.getenv("FAKE_VALUE") + " home " + (System.getenv("HOME") != null));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null; ) System.out.println("in " + line);
        System.out.flush();
        if (mode.equals("wait")) Thread.sleep(60_000);
        System.exit(mode.equals("fail") ? 3 : 0);
    }
}
