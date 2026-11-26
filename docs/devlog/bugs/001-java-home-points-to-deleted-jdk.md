# 001: Maven Wrapper fails because JAVA_HOME points to a deleted JDK
- Date: 2026-11-26
- Symptom: `.\mvnw.cmd -pl common test` exited with code 1 and printed: "The JAVA_HOME environment variable is not defined correctly, this environment variable is needed to run this program."
- Root cause: The system-wide (Machine) `JAVA_HOME` was `C:\Program Files\Java\jdk-17`, a folder that no longer exists (an old JDK 17 had been removed). `java` on the PATH still worked (it resolved to `C:\Program Files\Java\jdk-25.0.2\bin\java.exe`), which hid the problem until a tool read `JAVA_HOME` directly. The Maven Wrapper uses `JAVA_HOME` to find Java.
- Fix: Set the Machine `JAVA_HOME` to `C:\Program Files\Java\jdk-25.0.2` from an admin PowerShell: `[Environment]::SetEnvironmentVariable("JAVA_HOME","C:\Program Files\Java\jdk-25.0.2","Machine")`. No project files changed.
- How we found it: Compared `(Get-Command java).Source` (JDK 25) with `JAVA_HOME` at User, Machine and Process scope, then `Test-Path` showed the JDK 17 folder had no `java.exe`.
- Prevention: README setup steps say to set `JAVA_HOME` to a JDK 25 and verify with `.\mvnw.cmd -v`. No automated test, since this is machine config, not project code. Note: already-open terminals keep the old value until restarted.
- Interview angle: "The build failed even though `java` worked, because PATH and JAVA_HOME are separate: PATH finds the `java` command, while build tools read JAVA_HOME. Mine pointed to an uninstalled JDK. I traced it by checking each environment-variable scope and fixed the system variable."
