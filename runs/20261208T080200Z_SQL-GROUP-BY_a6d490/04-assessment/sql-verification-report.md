# Проверка SQL практики №65

Результат: **PASS, 9/9 сценариев**. Реально выполнено 08.12.2026 в PostgreSQL контейнера `analystgym-pg` командой `docker exec -i -u postgres analystgym-pg psql -X -qAt -U postgres -d postgres -v ON_ERROR_STOP=1` из скрипта `04-assessment/verify-sql.mjs`.

Изоляция: одна транзакция `BEGIN/ROLLBACK`, только `CREATE TEMP TABLE checks` и восемь учебных строк из `03-lecture/assets/group-by-data.md`. Прикладные таблицы не читались и не изменялись. SQL-вывод программно сравнен с `expectedRows` из draft.json; числовые AVG нормализованы по значению, NULL явно различается с нулём.

| Сценарий | Наблюдаемый результат |
| --- | --- |
| Q3 DISTINCT | closed, in_review, new |
| Q4 статус + COUNT/SUM | closed: 3/150; in_review: 3/50; new: 2/0 |
| Q5 два ключа | 6 строк; closed/declaration: 2/110; closed/gift: 1/40; in_review/declaration: 1/NULL; in_review/gift: 2/50; new/declaration: 1/NULL; new/gift: 1/0 |
| Q6 declaration + статусы | closed: 2/110; in_review: 1/NULL; new: 1/NULL |
| Q7 исправленная сводка | closed: 3; in_review: 3; new: 2 |
| Q8 in_review + COUNT/COUNT/AVG | 3/2/25 |
| Q9 closed по типам + COUNT/SUM/AVG | declaration: 2/110/55; gift: 1/40/40 |
| Q6-empty: check_id < 0 | 0 строк |
| Q7-id: ID добавлен в ключ | 8 строк, каждое количество равно 1 |

Повторная проверка: `node runs/20261208T080200Z_SQL-GROUP-BY_a6d490/04-assessment/verify-sql.mjs` из корня репозитория. Неверный запрос Q7 указан как упражнение на исправление и не запускался в этой транзакции; проверены исправленный вариант и ошибочная по смыслу детализация с ID.
