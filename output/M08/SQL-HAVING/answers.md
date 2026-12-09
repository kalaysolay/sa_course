# Ответы 66. HAVING

Все результаты относятся к девяти исходным строкам из [практики](exercises.md). SQL ниже рассчитан на PostgreSQL.

## 1. Уровень условия

Состояние обращения проверяем в WHERE status = 'needs_review'. Количество проверяем в HAVING COUNT(*) >= 2 после группировки по employee_id. WHERE определяет, какие обращения считаем; HAVING определяет, какие полученные группы показываем.

Если сначала считать все обращения сотрудника, закрытые тоже изменят показатель. Оба условия нужны и решают разные части требования.

## 2. Строки и группы

После WHERE: request_id 1, 2, 4, 6, 7, 8. До HAVING: (101, 2), (102, 1), (103, 3). Итог: (101, 2), (103, 3). У 104 не осталось строк после WHERE; у 102 возникла группа, но количество 1 не прошло порог 2.

Отсутствующая группа и существующая группа, исключённая по показателю, — разные причины отсутствия сотрудника в отчёте.

## 3. Ровно на границе

Для «не менее двух» используем >= 2: (101, 2), (103, 3). Для «больше двух» — > 2: (103, 3). Для «не менее четырёх» — >= 4: пустой результат. Сотрудник 101 с двумя обращениями проверяет включение границы.

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2
ORDER BY employee_id;
```

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) > 2
ORDER BY employee_id;
```

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 4
ORDER BY employee_id;
```

Пустой результат третьего запроса корректен: после отбора по состоянию ни у одного сотрудника нет четырёх обращений.

## 4. Агрегат в WHERE

Убираем COUNT(*) >= 2 из WHERE и добавляем HAVING COUNT(*) >= 2 после GROUP BY. Итог: (101, 2), (103, 3). WHERE отбирает исходные строки; агрегат группы этого же уровня запроса ещё не является доступным условием такого отбора.

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2
ORDER BY employee_id;
```

Исправление должно сохранить WHERE по состоянию. Удаление всего WHERE включило бы закрытые обращения и изменило задачу.

## 5. Выходной алиас

review_count — выходной алиас SELECT, а не исходный столбец. В PostgreSQL он недоступен в HAVING. Заменяем условие на HAVING COUNT(*) >= 2; AS review_count сохраняем. Итог: (101, 2), (103, 3).

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2
ORDER BY employee_id;
```

Разрешение выходных алиасов в ORDER BY PostgreSQL не означает такого же разрешения в HAVING. Не переносим эту особенность автоматически на другие диалекты.

## 6. Запрос работает, смысл изменился

Требованию не соответствует. Условие risk_score >= 80 оставляет только обращения 1, 4 и 6. Результат: (101, 1), (102, 1), (103, 1). С добавлением HAVING COUNT(*) >= 2 результат пустой. Для исходного требования убираем условие по баллу и используем обычный запрос с HAVING.

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2
ORDER BY employee_id;
```

Подмена отбора групп отбором исходных обращений меняет сам показатель. Корректный синтаксис не гарантирует соответствия бизнес-вопросу.

## 7. Обращения и заполненные баллы

Для 103: COUNT(*) = 3, COUNT(risk_score) = 2, AVG(risk_score) = (90 + 50) / 2 = 70. Неверное условие не вернёт никого. Для количества обращений нужно HAVING COUNT(*) >= 3: результат (103, 3). NULL не является нулевым баллом и не входит в знаменатель AVG.

```sql
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 3
ORDER BY employee_id;
```

COUNT(столбец) измеряет заполненность столбца. При одной строке на обращение COUNT(*) измеряет обращения независимо от заполненности балла.

## 8. Группа с нулём

Результат пустой. После WHERE группы есть только у 101, 102 и 103; в каждой хотя бы одна строка. Группы 104 нет, поэтому HAVING COUNT(*) = 0 её не восстановит. В исходной таблице по-прежнему 9 строк: SELECT с HAVING их не удаляет.

Обычная группировка оставшихся строк не создаёт записи о сотрудниках, для которых ни одна строка не прошла WHERE. Поиск отсутствующих связанных записей требует отдельного приёма, который здесь не требуется.

## 9. Условие отчёта Compliance

Получаем (101, 2, 2, 70) и (103, 3, 2, 70). WHERE выбирает нужные состояния; GROUP BY задаёт строку отчёта; HAVING одновременно проверяет количество и средний балл. COUNT(*) учитывает и обращение 103 с неизвестным баллом; AVG учитывает только два известных значения. Граница 70 включается.

```sql
SELECT employee_id, COUNT(*) AS review_count,
       COUNT(risk_score) AS scored_count, AVG(risk_score) AS average_known_score
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2 AND AVG(risk_score) >= 70
ORDER BY employee_id;
```

Это проверяемое описание отчёта: определены исходные строки, единица результата, показатели и границы. Канонический проектный артефакт не требуется; сохраняем учебный SQL в материалах урока.

## Покрытие результатов обучения

| Результат обучения | Задания |
|---|---|
| LO1: Объяснить на строках и группах, что отбирают WHERE и HAVING и почему результат агрегата этой же группы не проверяют в WHERE. | 1, 2, 4, 6, 9 |
| LO2: Перевести требование Compliance об отборе групп по показателю в SELECT с WHERE, GROUP BY и HAVING; правильно выбрать > или >=. | 3, 9 |
| LO3: Вручную получить результат запроса на небольшой таблице и объяснить исчезновение группы после WHERE или HAVING. | 2, 3, 6, 7, 8, 9 |
| LO4: Найти и исправить ошибки: агрегат в WHERE, неподходящий уровень фильтра, алиас SELECT в HAVING PostgreSQL, COUNT(nullable_column) вместо COUNT(*). | 4, 5, 6, 7, 9 |
