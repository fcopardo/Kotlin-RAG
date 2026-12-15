// The platform services core needs and can't share across targets (SPEC §23): interfaces only, in Kotlin with no
// Java (checkCoreJava checks it). :platform-jvm implements them for the JVM and Android; an iOS or web build would
// implement them in its own source sets, or in Swift or TypeScript.
