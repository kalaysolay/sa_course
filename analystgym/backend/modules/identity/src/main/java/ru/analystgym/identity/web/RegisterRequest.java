package ru.analystgym.identity.web;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Заявка на регистрацию. Пароль сырой только здесь — дальше только bcrypt.
 * Имя необязательно: форма его не спрашивает, указать можно в кабинете.
 */
public record RegisterRequest(
        @Email @NotBlank String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @Size(max = 100) String name) {
}
