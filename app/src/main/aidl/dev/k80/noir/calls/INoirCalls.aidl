package dev.k80.noir.calls;

/** What NOIR Dialer tells the agent of its own user. The same file is in both apps. Only add at the end. */
interface INoirCalls {
    int version() = 1;
    /** what: log, messages or recordings. Answers text, or null if the user has not allowed it. */
    String read(String what, String search, int most) = 2;
    /** what: block, note or remind. at: milliseconds since 1970, only for remind. Answers text, or null if the user has not allowed it. */
    String change(String what, String number, String text, long at) = 3;
}
