<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs mcp">
  <xsl:variable name="payload_result_to_success" as="map(xs:string, xs:string)">
    <xsl:map>
      <xsl:map-entry key="'success'" select="'true'"/>
      <xsl:map-entry key="'failure'" select="'false'"/>
    </xsl:map>
  </xsl:variable>
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:function name="mcp:parse-xml" as="node()?">
    <xsl:param name="text" as="item()*"/>
    <xsl:variable name="xml" select="string(($text)[1])"/>
    <xsl:if test="starts-with(normalize-space($xml), '&lt;')">
      <xsl:try>
        <xsl:sequence select="parse-xml($xml)"/>
        <xsl:catch>
          <xsl:try>
            <xsl:sequence select="parse-xml-fragment($xml)"/>
            <xsl:catch/>
          </xsl:try>
        </xsl:catch>
      </xsl:try>
    </xsl:if>
  </xsl:function>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/map/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="operation" select="*[normalize-space(@key)='operation'][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="mcp:values($operation) = 'Login'">
        <xsl:apply-templates select="." mode="event_type_login"/>
      </xsl:when>
      <xsl:when test="mcp:values($operation) = 'GetAccount'">
        <xsl:apply-templates select="." mode="event_type_read"/>
      </xsl:when>
      <xsl:when test="mcp:values($operation) = 'UpdateAccount'">
        <xsl:apply-templates select="." mode="event_type_update"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('operation=', string(($operation)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('client_ip', 'operation', 'payload', 'service', 'time'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
      <xsl:variable name="mcp_record" select="."/>
      <xsl:variable name="mcp_read" as="xs:string*" select="('client_ip', 'operation', 'payload//Account/@id', 'payload//Result', 'payload//User', 'service', 'time')"/>
      <xsl:for-each select="*[normalize-space(@key) = ('payload')]/descendant-or-self::*[not(*)][normalize-space(.)]">
        <xsl:variable name="mcp_path" select="replace(string-join(for $k in ancestor-or-self::*[@key][. &gt;&gt; $mcp_record]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''), '^\.', '')"/>
        <xsl:choose>
          <xsl:when test="$mcp_path = ('payload') and exists(mcp:parse-xml(.))">
            <!-- XML held as text: not checked -->
          </xsl:when>
          <xsl:otherwise>
            <xsl:if test="not(some $read in $mcp_read satisfies ($mcp_path = $read or starts-with($mcp_path, concat($read, '.')) or starts-with($mcp_path, concat($read, '['''))))">
              <xsl:variable name="mcp_unread" select="concat('mcp-unread:', $mcp_path)"/>
              <xsl:if test="not(string(stroom:get($mcp_unread)))">
                <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
                <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', $mcp_path, ' (map it, or list it in ignored_fields to leave it out)'))"/>
              </xsl:if>
            </xsl:if>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'login': records where operation = Login. Writes an Authenticate event (TypeId Authenticate-Logon) from
       operation, payload//User, payload//Result. -->
  <xsl:template match="node()" mode="event_type_login">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>A client signed in through the gateway</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:if test="mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:User[normalize-space(.)]">
            <User>
              <Id>
                <xsl:value-of select="(mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:User)[1]"/>
              </Id>
            </User>
          </xsl:if>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:sequence select="mcp:data('operation', *[normalize-space(@key)='operation'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'read': records where operation = GetAccount. Writes a View event (TypeId View-Account) from operation,
       payload//Account/@id, payload//Result. -->
  <xsl:template match="node()" mode="event_type_read">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>View-Account</TypeId>
        <Description>A client read an account</Description>
        <View>
          <Object>
            <Type>Account</Type>
            <xsl:if test="mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:Account/@*:id[normalize-space(.)]">
              <Id>
                <xsl:value-of select="(mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:Account/@*:id)[1]"/>
              </Id>
            </xsl:if>
          </Object>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:sequence select="mcp:data('operation', *[normalize-space(@key)='operation'])"/>
        </View>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'update': records where operation = UpdateAccount. Writes an Update event (TypeId Update-Account) from
       operation, payload//Account/@id, payload//Result. -->
  <xsl:template match="node()" mode="event_type_update">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Update-Account</TypeId>
        <Description>A client updated an account</Description>
        <Update>
          <After>
            <Object>
              <Type>Account</Type>
              <xsl:if test="mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:Account/@*:id[normalize-space(.)]">
                <Id>
                  <xsl:value-of select="(mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:Account/@*:id)[1]"/>
                </Id>
              </xsl:if>
            </Object>
          </After>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:sequence select="mcp:data('operation', *[normalize-space(@key)='operation'])"/>
        </Update>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'login', 'read', 'update' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='time'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='time'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'login', 'read', 'update' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>API Gateway</Name>
        <Environment>Eval</Environment>
      </System>
      <xsl:if test="*[normalize-space(@key)='service'][normalize-space(.)]">
        <Generator>
          <xsl:value-of select="(*[normalize-space(@key)='service'])[1]"/>
        </Generator>
      </xsl:if>
      <Device>
        <HostName>apigw01</HostName>
      </Device>
      <xsl:if test="*[normalize-space(@key)='client_ip'][normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(*[normalize-space(@key)='client_ip'])[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:if test="mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:User[normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:User)[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- outcome: shared by the rules 'login', 'read', 'update' -->
  <xsl:template match="node()" mode="outcome">
    <xsl:if test="exists($payload_result_to_success?((mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:Result)[1]))">
      <Outcome>
        <Success>
          <xsl:value-of select="$payload_result_to_success?((mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:Result)[1])[1]"/>
        </Success>
      </Outcome>
    </xsl:if>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
  <xsl:function name="mcp:values" as="node()*">
    <!-- A field's values: an array's items, or the field itself; blanks left out -->
    <xsl:param name="field" as="node()*"/>
    <xsl:sequence select="$field/(if (self::*:array) then * else .)[normalize-space(.)]"/>
  </xsl:function>
</xsl:stylesheet>
