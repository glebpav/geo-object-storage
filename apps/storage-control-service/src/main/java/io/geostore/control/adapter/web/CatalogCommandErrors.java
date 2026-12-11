package io.geostore.control.adapter.web;

import io.geostore.control.domain.model.CatalogCommandConflict;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class CatalogCommandErrors {
    @ExceptionHandler(CatalogCommandConflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void commandConflict() {}
}
