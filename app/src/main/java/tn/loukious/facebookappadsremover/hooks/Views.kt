package tn.loukious.facebookappadsremover.hooks

/** True when the instance's class or a superclass is [className] (from any classloader). */
internal fun inheritsFrom(instance: Any, className: String): Boolean =
    generateSequence<Class<*>>(instance.javaClass) { it.superclass }.any { it.name == className }
