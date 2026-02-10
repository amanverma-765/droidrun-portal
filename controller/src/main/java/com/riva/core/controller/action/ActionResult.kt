package com.riva.core.controller.action

sealed class ActionResult {
    data class Success(val message: String = "") : ActionResult()
    data class Failure(val reason: String) : ActionResult()
    val isSuccess get() = this is Success
}
