/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api

import io.github.rwpp.api.command.Commands

/**
 * 全局命令注册表，宿主与扩展都在这一份实例上注册命令。
 */
val commands = Commands()
