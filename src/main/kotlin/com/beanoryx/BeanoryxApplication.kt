package com.beanoryx

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException

@SpringBootApplication
class BeanoryxApplication

fun main(args: Array<String>) {
    runApplication<BeanoryxApplication>(*args)
}

fun notFound(what: String) = ResponseStatusException(HttpStatus.NOT_FOUND, "$what 찾을 수 없습니다.")

fun badRequest(message: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, message)

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException::class)
    fun conflict(): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "저장할 수 없는 값이 있습니다.")
}
