# Automation

NOIR provides saved **Tasks** and conversation-scoped **Loops**. Open **Settings → Automation** to control model access and Android background execution.

## Tasks

Open **Tasks** from the app navigation to create and manage saved prompts. A Task contains a name and prompt, an optional model override, and a schedule: only by hand, once, every few hours, daily, weekly, monthly, yearly, or a custom five-field cron schedule.

Use **Run now** to execute a Task without waiting for its schedule. Each execution creates history with its status and generated conversation. Disabling scheduled execution keeps the Task available for manual runs. A one-time schedule must be in the future.

### Where a Task runs

With NOIR Sync connected, **Runs on** offers three choices:

- **Server**: the NOIR server runs the Task, even when the phone is off. New Tasks use this while a server is connected.
- **This phone**: the app runs it.
- **Server, then phone**: the server runs it, and the phone takes over when the server cannot be reached.

Tasks that existed before stay where they were. If only the phone's connection is down while the server still works, a **Server, then phone** Task can run on both. Choose one side for a Task that must never run twice.

### Backup models

When a model cannot be reached, is over its limit or gives no answer, a backup model goes on where it stopped. Tool calls that already ran are not repeated. Set backup models for all Tasks, or give one Task its own list. NOIR asks before a cloud model may take over from a local one, because the prompt then leaves your device.

### When a Task is cut off

If the connection is lost, or Android ends the app in the middle of a scheduled Task, the Task goes on in the same chat as soon as that is possible. The AI is told to check first what is already done. A Task that ends the app again and again within minutes is given up after a few times.

You can change a Task while it runs, or turn it off. The run goes on with what it was given, and the change counts from the next time on. To end the run itself, press Stop in its chat.

## Conversation Loops

A Loop belongs to one conversation and starts another generation after a configured interval. It may inject a prompt on each cycle and has a maximum-cycle safety limit. Only one active Loop can belong to a conversation.

## Work Until It Is Done

A long task goes on step by step until the AI says that it is finished. Tap the tools button next to the message field and choose **Work until it is done**, or, with **Access Tasks and Loops** on, just ask for it in the chat.

Every step is a new answer in the same chat. If one reaches the output limit or the chat gets very long, that does not matter: the AI keeps notes, and every step gets the task and the notes again. The bar above the message field shows the step, and lets you stop.

It stops and asks you when it needs you, when nothing happened in three steps in a row, when the model does not answer several times, when your spending limit is reached, or when the steps or hours you set are used up. Without your own numbers there is no such limit. You can set up to 1,000 steps and 720 hours, and **Go on** gives it the same number again. You get a notification when it is finished or waits. At most 5 long tasks run at the same time.

!!! warning
    Every step costs tokens like a normal message. Commands and other tools still ask you if you set them to ask, so a task can wait for your answer.

Android may limit how long an app works in the background each day. The steps then come more slowly, and go on normally when you open NOIR. For work that takes many hours, a long task on the NOIR server is the better choice.

## Tools

**Access Tasks and Loops** is disabled by default. When enabled, the model can create, list, change, pause and delete Tasks and can start or stop the current conversation's Loop. The permission is checked again when a tool executes, so turning it off blocks a previously proposed call from changing automation state.

You can ask in your own words, such as "every weekday at nine" or "once, tomorrow evening". The model reads back when the Task runs first.

!!! warning
    Enable automation access only when you want the model to change persistent schedules. A scheduled prompt can call providers and enabled tools in the background.

## Background Execution

NOIR normally uses battery-friendly inexact alarms, so Android may delay a run.

**Exact Execution** requests exact alarms for Tasks and Loops. On Android 12 and newer, enabling it opens the system **Alarms & reminders** access flow when needed. If access is denied or later revoked, NOIR turns Exact Execution off and falls back to inexact scheduling.

**Battery Optimization** reports whether Android is currently optimizing NOIR. Tap the row to open Android's general battery-optimization settings. NOIR refreshes the status when the page opens or resumes; it does not directly request an exemption for itself.

Exact alarms and a battery-optimization exemption can improve background reliability, but they do not override network, device-vendor, or other Android background restrictions.

## Reliability

Tasks and Loops use the normal conversation generation pipeline and do not create a second writer when a conversation is busy. Running automation displays an ongoing notification. If a target conversation is already generating, the automation reports a busy outcome instead of creating a competing run.
