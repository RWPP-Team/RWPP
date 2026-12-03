package io.github.rwpp.api.aoi.core

/**
 * KCP 的会话标号。
 *
 * 数据报在分配传输会话之前就按这个值校验，因此服务端与客户端必须一致。它属于 AOI 自己的线协议，
 * 由这里给出，不由传输层决定。
 */
const val AOI_CONV = 0x5645494c
