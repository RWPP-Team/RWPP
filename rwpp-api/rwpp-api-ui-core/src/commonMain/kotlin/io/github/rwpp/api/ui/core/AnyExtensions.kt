/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:JvmName("anyKt")
@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.ui.core

import java.lang.reflect.Modifier
import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.declaredMemberProperties

fun <T : Any> T.setPropertyFromObject(obj: T) {
    obj::class.declaredMemberProperties.forEach { member ->
        if (member is KMutableProperty<*>) {
            member.setter.call(this, member.getter.call(obj))
        }
    }
}

fun <T : Any> T.printObject(targetClass: Class<*> = this::class.java) {
    println("class: " + targetClass.canonicalName + ": $this" + " {")
    targetClass.declaredFields.forEach { field ->
        field.isAccessible = true
        val static = Modifier.isStatic(field.modifiers)
        val v = if (static) field.get(null) else field.get(this)
        println(
            (if (static) "static: " else "") + field.name + ": " + when (v) {
                is Array<*> -> "[size:${v.size}{${v.joinToString(", ")}}]"
                is List<*> -> "[size:${v.size}{${v.joinToString(", ")}}]"
                else -> v
            },
        )
    }
    println("}")
}