/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api

import io.github.rwpp.api.command.Commands

/**
 * 全局命令注册表，宿主与扩展都在这一份实例上注册命令。
 */
val commands = Commands()
