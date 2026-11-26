# Лекция 38. SOAP

Сотрудник заполняет декларацию о подарке. Перед отправкой Compliance спрашивает кадровую систему, активен ли сотрудник с идентификатором `42`. Кадровая система уже предоставляет операцию `GetEmployeeStatus` через SOAP. Задача аналитика — прочитать контракт, понять, какие данные отправлять, и описать, как Compliance обработает ответ.

Вы ещё встретите SOAP в работе. Например, когда новый портал подключают к существующей кадровой системе или когда команда сопровождает старый обмен с партнёром. SOAP встречается и в действующих облачных продуктах. У Oracle Fusion Cloud есть документация по SOAP-сервисам и их контрактам. [Документация Oracle](https://docs.oracle.com/en/cloud/saas/sales/oesws/toc.htm)

## Запрос, ответ и ошибка SOAP

**SOAP** — протокол обмена структурированными сообщениями. Он определяет, как устроен XML-конверт сообщения. В нашем примере Compliance отправляет этот XML по HTTP и ждёт ответа на тот же вызов.

```mermaid
sequenceDiagram
    participant C as Compliance
    participant H as Кадровая система
    C->>H: GetEmployeeStatus, employeeId = 42
    alt Запрос обработан
        H-->>C: HTTP 200, SOAP-ответ со статусом
    else Ошибка обработки SOAP
        H-->>C: HTTP 500, SOAP Fault
    end
```

Обе ветки показывают ответ кадровой системы. Если Compliance дождался тайм-аута, ответа у него нет, поэтому результат проверки неизвестен.

### Запрос

```xml
<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
               xmlns:hr="urn:example:hr">
  <soap:Body>
    <hr:GetEmployeeStatusRequest>
      <hr:employeeId>42</hr:employeeId>
    </hr:GetEmployeeStatusRequest>
  </soap:Body>
</soap:Envelope>
```

`Envelope` — обязательный корневой элемент сообщения. Внутри него есть обязательный `Body` с данными вызова. Здесь в теле запроса один прикладной элемент `GetEmployeeStatusRequest` с одним полем `employeeId`. Перед `Body` может стоять необязательный `Header` со служебными данными, например идентификатором для трассировки вызова. В нашем контракте такой заголовок не предусмотрен. `Header` внутри XML и заголовки HTTP относятся к разным уровням обмена.

В XML перед именем тега может стоять **префикс**. Объявление `xmlns:hr="urn:example:hr"` связывает префикс `hr` с **пространством имён** (namespace) кадрового контракта. Пространство имён входит в полное имя элемента. Префикс можно поменять, если он указывает на то же пространство имён. Префикс `soap` связан с пространством имён конверта SOAP 1.1. У SOAP 1.2 оно другое, поэтому при подключении к сервису сверяйте версию с контрактом.

### Успешный ответ

```xml
<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
               xmlns:hr="urn:example:hr">
  <soap:Body>
    <hr:GetEmployeeStatusResponse>
      <hr:status>ACTIVE</hr:status>
    </hr:GetEmployeeStatusResponse>
  </soap:Body>
</soap:Envelope>
```

В этом примере `ACTIVE` разрешает продолжить отправку декларации, а `INACTIVE` останавливает её. Оба значения могут прийти в ответе с HTTP 200. Код 200 сообщает об успешной обработке запроса. Решение для декларации зависит от поля `status`.

### SOAP Fault

Если вместо номера `42` клиент передаст `abc`, учебный сервис вернёт HTTP 500 с таким телом ответа.

```xml
<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
               xmlns:hr="urn:example:hr">
  <soap:Body>
    <soap:Fault>
      <faultcode>soap:Client</faultcode>
      <faultstring>Invalid employeeId</faultstring>
      <detail>
        <hr:InvalidEmployeeId>Expected a positive integer</hr:InvalidEmployeeId>
      </detail>
    </soap:Fault>
  </soap:Body>
</soap:Envelope>
```

`Fault` — элемент внутри `Body`, который сообщает об ошибке. В SOAP 1.1 `faultcode` задаёт категорию ошибки, а `faultstring` даёт описание для человека. При ошибке обработки содержимого `Body` элемент `detail` передаёт прикладные подробности. Код `soap:Client` здесь указывает на проблему в запросе. Compliance останавливает отправку и сообщает, что проверку выполнить не удалось. При разборе сбоя команда смотрит и на HTTP-статус, и на XML. Например, промежуточный сервер может вернуть ошибку HTTP без SOAP-конверта. [W3C SOAP 1.1, разделы 4 и 6](https://www.w3.org/TR/2000/NOTE-SOAP-20000508/)

## XSD задаёт правила для XML

**XSD** (XML Schema Definition) описывает допустимую структуру XML. Например, в запросе нужен ровно один `employeeId`, причём его значение должно быть положительным целым числом. По XSD можно проверить прикладной элемент внутри `Body` до обращения к сервису. Существует ли сотрудник с таким номером, выясняет кадровая система.

Ниже файл `employee-status.xsd`. В нём два глобальных элемента, то есть объявленных прямо внутри `xs:schema`. Один задаёт форму запроса, другой — ответа.

```xml
<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
           xmlns:hr="urn:example:hr"
           targetNamespace="urn:example:hr"
           elementFormDefault="qualified">
  <xs:element name="GetEmployeeStatusRequest">
    <xs:complexType>
      <xs:sequence>
        <xs:element name="employeeId" type="xs:positiveInteger"/>
      </xs:sequence>
    </xs:complexType>
  </xs:element>

  <xs:simpleType name="EmployeeStatus">
    <xs:restriction base="xs:string">
      <xs:enumeration value="ACTIVE"/>
      <xs:enumeration value="INACTIVE"/>
    </xs:restriction>
  </xs:simpleType>

  <xs:element name="GetEmployeeStatusResponse">
    <xs:complexType>
      <xs:sequence>
        <xs:element name="status" type="hr:EmployeeStatus"/>
      </xs:sequence>
    </xs:complexType>
  </xs:element>
</xs:schema>
```

| Элемент XSD | Что искать в нём |
| --- | --- |
| `xs:schema` | Корень схемы. `targetNamespace` задаёт пространство имён её глобальных объявлений. `elementFormDefault="qualified"` в примере относит к нему и вложенные элементы `employeeId` и `status`. |
| `xs:element` | Объявление XML-элемента. `name` задаёт имя, а тип может быть указан через `type` или описан внутри объявления. |
| `xs:complexType` и `xs:sequence` | Состав элемента с вложенными тегами. Если в `sequence` несколько тегов, они идут в порядке объявления. |
| `xs:simpleType`, `xs:restriction`, `xs:enumeration` | Тип для простого значения и его ограничения. У `EmployeeStatus` ровно два допустимых значения. |
| `xs:attribute` | Объявление XML-атрибута, например `source` в `<status source="hr">ACTIVE</status>`. В нашем контракте атрибутов у `status` нет. |

У `employeeId` опущены `minOccurs` и `maxOccurs`. По умолчанию оба равны `1`, поэтому элемент обязателен и встречается ровно один раз. Если указать `minOccurs="0"`, его можно будет пропустить. Строка `abc` и число `0` не пройдут проверку типа `positiveInteger`. Элемент `<employeeId>42</employeeId>` без объявления подходящего пространства имён тоже не пройдёт. [W3C XML Schema Primer, раздел 2](https://www.w3.org/TR/xmlschema-0/#Basic)

## WSDL описывает вызов сервиса

**WSDL** (Web Services Description Language) описывает, какие операции предлагает сервис, какие сообщения они принимают и возвращают, как их отправлять и куда. Когда вам дают WSDL на сопровождение, начните с интересующей операции и проследите её связи с сообщениями, XSD и адресом.

Кадровый сервис — приложение, которое предоставляет операции с кадровыми данными. **Endpoint** — сетевой адрес, по которому к нему обращается клиент. В примере домен `hr.example.test` обозначает узел, а путь `/soap/employees` выбирает точку входа на нём. Эти части образуют учебный адрес, по которому в реальной интеграции отправлялся бы HTTP-запрос.

Ниже компактный WSDL 1.1 с одной операцией и одним адресом. В разделе `types` он подключает файл XSD, который мы только что разобрали.

```xml
<definitions xmlns="http://schemas.xmlsoap.org/wsdl/"
             xmlns:xs="http://www.w3.org/2001/XMLSchema"
             xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
             xmlns:hr="urn:example:hr"
             xmlns:tns="urn:example:hr:service"
             targetNamespace="urn:example:hr:service">
  <types>
    <xs:schema>
      <xs:import namespace="urn:example:hr" schemaLocation="employee-status.xsd"/>
    </xs:schema>
  </types>

  <message name="StatusInput">
    <part name="payload" element="hr:GetEmployeeStatusRequest"/>
  </message>
  <message name="StatusOutput">
    <part name="payload" element="hr:GetEmployeeStatusResponse"/>
  </message>

  <portType name="EmployeePortType">
    <operation name="GetEmployeeStatus">
      <input message="tns:StatusInput"/>
      <output message="tns:StatusOutput"/>
    </operation>
  </portType>

  <binding name="EmployeeSoapBinding" type="tns:EmployeePortType">
    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
    <operation name="GetEmployeeStatus">
      <soap:operation soapAction="urn:example:hr:GetEmployeeStatus"/>
      <input><soap:body use="literal"/></input>
      <output><soap:body use="literal"/></output>
    </operation>
  </binding>

  <service name="EmployeeService">
    <port name="EmployeeSoapPort" binding="tns:EmployeeSoapBinding">
      <soap:address location="https://hr.example.test/soap/employees"/>
    </port>
  </service>
</definitions>
```

| Элемент WSDL 1.1 | Что из него узнать |
| --- | --- |
| `definitions` | Корень WSDL. Здесь объявлены пространства имён самого WSDL и связанных определений. |
| `types` | Где искать XML-описания данных. XSD можно включить в WSDL или подключить из отдельного файла. |
| `message` и `part` | Из каких частей состоит сообщение. Здесь одна часть с прямой ссылкой на элемент XSD. |
| `portType`, `operation`, `input` и `output` | Какие операции доступны и какие сообщения идут на вход и выход каждой операции. |
| `binding` | Как вызвать операцию. Здесь SOAP поверх HTTP, стиль `document`, использование `literal` и значение `SOAPAction`. |
| `service` и `port` | Где доступен сервис. `port` связывает конкретный `binding` с адресом из `soap:address`. |

В `portType` найдите `GetEmployeeStatus`. Его `input` ссылается на `StatusInput`. Откройте это `message` и посмотрите на атрибут `element` у `part`. Он указывает на `hr:GetEmployeeStatusRequest`. Именно этот элемент стоит сразу внутри `Body` в примере с `document/literal`. Имя операции и имя XML-элемента могут различаться. Ответ читается тем же способом через `output`. [W3C WSDL 1.1, разделы 2 и 3](https://www.w3.org/TR/2001/NOTE-wsdl-20010315)

Теперь найдите `service`, его `port` и указанный в порте `binding`. Адрес берём из `soap:address`, а значение `SOAPAction` — из `soap:operation` нужной операции. Для используемого здесь SOAP 1.1 поверх HTTP отправляем запрос методом `POST`. Вот HTTP-строка запроса и основные заголовки перед XML-конвертом.

```http
POST /soap/employees HTTP/1.1
Host: hr.example.test
Content-Type: text/xml; charset=utf-8
SOAPAction: "urn:example:hr:GetEmployeeStatus"
```

## Что проверить перед подключением

Сверьте версию SOAP, адрес нужной среды, операцию и `SOAPAction` с владельцем сервиса. Попросите пример успешного ответа и пример ошибки. Отдельно согласуйте, что кадровая система возвращает для неизвестного номера сотрудника. Такое поведение из нашей XSD вывести нельзя: она проверяет форму данных. Для Compliance зафиксируйте отдельные сценарии на `ACTIVE`, `INACTIVE`, `Fault` и тайм-аут.

## Источники

- [W3C SOAP 1.1](https://www.w3.org/TR/2000/NOTE-SOAP-20000508/)
- [W3C SOAP 1.2 Part 1](https://www.w3.org/TR/soap12-part1/)
- [W3C WSDL 1.1](https://www.w3.org/TR/2001/NOTE-wsdl-20010315)
- [W3C XML Schema Primer](https://www.w3.org/TR/xmlschema-0/)
- [Oracle Fusion Cloud SOAP Web Services](https://docs.oracle.com/en/cloud/saas/sales/oesws/toc.htm)
