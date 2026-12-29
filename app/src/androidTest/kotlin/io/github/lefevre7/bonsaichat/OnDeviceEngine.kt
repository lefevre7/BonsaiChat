package io.github.lefevre7.bonsaichat

/**
 * Tests that run the real engine with a model: left out of connectedDebugAndroidTest unless asked for with
 * -Pandroid.testInstrumentationRunnerArguments.engine=true (app/build.gradle.kts).
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class OnDeviceEngine
