package com.dallay.onyx

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
