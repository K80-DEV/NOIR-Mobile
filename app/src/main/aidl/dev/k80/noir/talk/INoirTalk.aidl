package dev.k80.noir.talk;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

/**
 * What NOIR lends to NOIR Dialer: ears, a model without tools, and a voice. Nothing here reads chats, memories or files.
 * Only add at the end: the two apps are updated separately.
 */
interface INoirTalk {
    int version() = 1;
    /** agent, agent_pronouns, user, user_pronouns, language; missing: what is not set up (ears, model, voice); online: services that get the call. */
    Bundle about() = 2;
    /** The words in 16-bit mono sound of 16000 Hz. Answers text or problem. */
    Bundle hear(in ParcelFileDescriptor sound) = 3;
    /** One answer of the chosen model. It gets exactly these two texts. Answers text or problem. */
    Bundle ask(String rules, String question) = 4;
    /** Writes the sample rate as four bytes, low byte first, and then 16-bit mono sound. Answers "" or what went wrong. */
    String say(String text, in ParcelFileDescriptor sound) = 5;
}
