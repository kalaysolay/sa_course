package ru.analystgym.billing.service;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.analystgym.billing.domain.WaitlistEntry;
import ru.analystgym.billing.repo.WaitlistRepository;

/**
 * Предзапись на пакет вместо paywall: email + телефон в БД, изучаем спрос.
 * Email храним строчными, телефон — с кодом страны (8 → 7, 10 цифр без кода → добавляем 7;
 * иностранный номер принимаем только с явным «+»). Дубль email — 409;
 * новый интерес к Team обновляет источник существующей записи.
 */
@Service
public class WaitlistService {

    private static final Pattern EMAIL =
            Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");

    private final WaitlistRepository waitlist;
    private final String legalVersion;

    public WaitlistService(WaitlistRepository waitlist, @Value("${legal.version}") String legalVersion) {
        this.waitlist = waitlist;
        this.legalVersion = legalVersion;
    }

    /** Почта строчными: регистр при сравнении не должен плодить дубли. */
    public static String normalizeEmail(String raw) {
        String email = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (email.length() < 3 || email.length() > 254 || !EMAIL.matcher(email).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad email");
        }
        return email;
    }

    /**
     * Телефон в виде «+код и номер»: фронт проверяет то же самое (waitlist.js),
     * но API обязано проверять само (фронт обходится curl).
     */
    public static String normalizePhone(String raw) {
        String digits = raw == null ? "" : raw.replaceAll("\\D", "");
        // Явный «+» — номер уже с кодом страны: ничего не дописываем, проверяем только длину (E.164).
        boolean explicitCode = raw != null && raw.trim().startsWith("+");
        if (!explicitCode && digits.startsWith("8") && digits.length() == 11) {
            digits = "7" + digits.substring(1);
        } else if (digits.length() == 10 && !explicitCode) {
            digits = "7" + digits;
        }
        boolean foreign = explicitCode && !digits.startsWith("7") && digits.matches("[1-9]\\d{7,14}");
        if (!foreign && !digits.matches("7\\d{10}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad phone");
        }
        return "+" + digits;
    }

    /** Повтор email — 409; переход к запросу для команды сохраняется в существующей записи. */
    @Transactional
    public WaitlistEntry join(String rawEmail, String rawPhone, String rawSource) {
        String email = normalizeEmail(rawEmail);
        String phone = normalizePhone(rawPhone);
        var existing = waitlist.findByEmail(email);
        if (existing.isPresent()) {
            // Интерес к Team не теряется, если эта почта уже записана на пакет.
            if ("team".equals(rawSource == null ? "" : rawSource.trim())
                    && !"team".equals(existing.get().getSource())) {
                existing.get().setSource("team");
                existing.get().setPhone(phone);
                existing.get().setConsent(legalVersion);
                return waitlist.save(existing.get());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already_registered");
        }
        WaitlistEntry entry = new WaitlistEntry();
        entry.setId(UUID.randomUUID());
        entry.setEmail(email);
        entry.setPhone(phone);
        entry.setConsent(legalVersion);
        String source = rawSource == null ? "" : rawSource.trim();
        entry.setSource(source.length() > 32 ? source.substring(0, 32) : source);
        return waitlist.save(entry);
    }

    @Transactional(readOnly = true)
    public List<WaitlistEntry> list(int limit) {
        List<WaitlistEntry> all = waitlist.findAllByOrderByCreatedAtDesc();
        int max = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        return all.size() > max ? all.subList(0, max) : all;
    }
}
