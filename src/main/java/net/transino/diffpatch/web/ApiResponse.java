package net.transino.diffpatch.web;

import lombok.Data;

/**
 * 统一返回结构。
 */
@Data
public class ApiResponse<T> {

    private boolean ok;

    private String message;

    private T data;

    public static <T> ApiResponse<T> ok(T data) {
        ApiResponse<T> response = new ApiResponse<T>();
        response.setOk(true);
        response.setData(data);
        return response;
    }

    public static <T> ApiResponse<T> ok(T data, String message) {
        ApiResponse<T> response = ok(data);
        response.setMessage(message);
        return response;
    }

    public static <T> ApiResponse<T> fail(String message) {
        ApiResponse<T> response = new ApiResponse<T>();
        response.setOk(false);
        response.setMessage(message);
        return response;
    }

    public static <T> ApiResponse<T> fail(String message, T data) {
        ApiResponse<T> response = fail(message);
        response.setData(data);
        return response;
    }
}
