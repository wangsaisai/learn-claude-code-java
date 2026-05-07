package com.bamboo.util;

import java.io.Console;
import java.util.Scanner;

/**
 * Drop-in replacement for JDK 25's {@code java.lang.IO}.
 * <p>
 * Provides minimal console I/O for the agent REPL:
 * <ul>
 *   <li>{@link #println(Object)} — print a line to stdout</li>
 *   <li>{@link #readln(String)} — display a prompt and read a line from stdin</li>
 * </ul>
 */
public final class IO {

    private static final Scanner SCANNER = new Scanner(System.in);

    private IO() {}

    /**
     * Prints the object's string representation followed by a newline.
     */
    public static void println(Object obj) {
        System.out.println(obj);
    }

    /**
     * Prints the prompt to stdout, then reads a full line from stdin.
     * Uses {@link Console} when available (real terminal) to support
     * ANSI prompts without buffering issues; falls back to Scanner.
     *
     * @throws java.util.NoSuchElementException if input is exhausted (EOF)
     */
    public static String readln(String prompt) {
        Console console = System.console();
        if (console != null) {
            return console.readLine("%s", prompt);
        }
        System.out.print(prompt);
        System.out.flush();
        return SCANNER.nextLine();
    }
}
