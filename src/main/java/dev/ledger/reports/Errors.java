package dev.ledger.reports;

import dev.ledger.importing.RegistryError;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.apache.tomcat.util.http.fileupload.impl.FileSizeLimitExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.http.HttpStatus;

@ControllerAdvice
public class Errors {
    public record Problem(String code,String source,Integer record,String field,String message) {}

    @ExceptionHandler(RegistryError.class)
    Object registry(RegistryError e,HttpServletRequest request) {
        return render(request,e.code.equals("file_too_large") ? 413 : 422,
                new Problem(e.code,e.source,e.record,e.field,e.getMessage()));
    }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    Object size(HttpServletRequest request,MaxUploadSizeExceededException e) {
        String source = null;
        for (Throwable cause=e; cause!=null; cause=cause.getCause()) {
            if (cause instanceof FileSizeLimitExceededException limit) source=limit.getFieldName();
        }
        return render(request,413,new Problem("file_too_large",source,null,null,"Каждый файл должен быть не больше 5 МиБ"));
    }
    @ExceptionHandler(MultipartException.class)
    Object malformedMultipart(HttpServletRequest request) {
        return render(request,400,new Problem("invalid_upload",null,null,null,"Передайте два файла в форме загрузки"));
    }
    @ExceptionHandler(MissingServletRequestPartException.class)
    Object missing(MissingServletRequestPartException e,HttpServletRequest request) {
        return render(request,400,new Problem("missing_file",e.getRequestPartName(),null,null,"Выберите оба файла"));
    }
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    Object invalid(MethodArgumentTypeMismatchException e,HttpServletRequest request) {
        int status = e.getName().equals("id") || e.getName().equals("number") ? 404 : 400;
        return render(request,status,new Problem(status==404?"not_found":"invalid_filter",null,null,e.getName(),
                status==404?"Отчёт или платёж не найден":"Некорректное значение параметра"));
    }
    @ExceptionHandler(ResponseStatusException.class)
    Object http(ResponseStatusException e,HttpServletRequest request) {
        int status = e.getStatusCode().value();
        return render(request,status,new Problem(status==404?"not_found":"invalid_request",null,null,null,e.getReason()));
    }
    private Object render(HttpServletRequest request,int status,Problem problem) {
        if (request.getRequestURI().startsWith("/api/")) return ResponseEntity.status(status).body(problem);
        var view = new ModelAndView(request.getRequestURI().equals("/reports")?"upload":"problem");
        view.addObject("problem",problem);
        view.setStatus(HttpStatus.valueOf(status));
        return view;
    }
}
