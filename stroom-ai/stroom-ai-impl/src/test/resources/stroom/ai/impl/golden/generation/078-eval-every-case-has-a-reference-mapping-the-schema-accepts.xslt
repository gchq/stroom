<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fn="http://www.w3.org/2005/xpath-functions" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="records:2" exclude-result-prefixes="stroom xs fn mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="records">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="record" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="message" select="data[normalize-space(@name)='message']/@value[normalize-space(.)]"/>
    <xsl:variable name="verb_parts" select="analyze-string(string($message[1]), '^statement: (\w+)[\s\S]*$')"/>
    <xsl:variable name="verb" select="$verb_parts/fn:match//fn:group[@nr=1][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="exists($message[matches(., '^connection authorized')])">
        <xsl:apply-templates select="." mode="event_type_connect"/>
      </xsl:when>
      <xsl:when test="exists($message[matches(., '^disconnection')])">
        <xsl:apply-templates select="." mode="event_type_disconnect"/>
      </xsl:when>
      <xsl:when test="$verb = 'SELECT'">
        <xsl:apply-templates select="." mode="event_type_query"/>
      </xsl:when>
      <xsl:when test="$verb = 'UPDATE'">
        <xsl:apply-templates select="." mode="event_type_update"/>
      </xsl:when>
      <xsl:when test="$verb = 'DELETE'">
        <xsl:apply-templates select="." mode="event_type_delete"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('message=', string(($message)[1])), concat('verb=', string(($verb)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('database', 'message', 'time', 'user'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'connect': records where message matches ^connection authorized. Writes an Authenticate event (TypeId
       Authenticate-Logon) from user, connect_database, application_name (connect_database, application_name
       extracted from message). -->
  <xsl:template match="node()" mode="event_type_connect">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>connection authorized</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <xsl:variable name="connect_database_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^connection authorized: user=\S+ database=(\S+) application_name=(\S+)$')"/>
          <xsl:sequence select="mcp:data('database', $connect_database_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:sequence select="mcp:data('application_name', $connect_database_parts/fn:match//fn:group[@nr=2])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'disconnect': records where message matches ^disconnection. Writes an Authenticate event (TypeId
       Authenticate-Logoff) from client_host, user, session_time, disconnect_database (client_host,
       session_time, disconnect_database extracted from message). -->
  <xsl:template match="node()" mode="event_type_disconnect">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:variable name="session_time_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^disconnection: session time: (\S+) user=\S+ database=(\S+) host=(\S+)$')"/>
      <EventSource>
        <xsl:apply-templates select="." mode="system"/>
        <Generator>PostgreSQL</Generator>
        <xsl:apply-templates select="." mode="device"/>
        <xsl:if test="$session_time_parts/fn:match//fn:group[@nr=3][normalize-space(.)]">
          <Client>
            <IPAddress>
              <xsl:value-of select="($session_time_parts/fn:match//fn:group[@nr=3])[1]"/>
            </IPAddress>
          </Client>
        </xsl:if>
        <xsl:apply-templates select="." mode="user"/>
      </EventSource>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <Description>disconnection</Description>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <xsl:sequence select="mcp:data('session_time', $session_time_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:sequence select="mcp:data('database', $session_time_parts/fn:match//fn:group[@nr=2])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'query': records where verb = SELECT. Writes a View event (TypeId Select-Rows) from message, verb,
       database (verb extracted from message). -->
  <xsl:template match="node()" mode="event_type_query">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Select-Rows</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <View>
          <Object>
            <Type>Database query</Type>
            <xsl:apply-templates select="." mode="name"/>
          </Object>
          <xsl:variable name="verb_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^statement: (\w+)[\s\S]*$')"/>
          <xsl:sequence select="mcp:data('verb', $verb_parts/fn:match//fn:group[@nr=1])"/>
        </View>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'update': records where verb = UPDATE. Writes an Update event (TypeId Update-Rows) from message, verb,
       database (verb extracted from message). -->
  <xsl:template match="node()" mode="event_type_update">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Update-Rows</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Update>
          <After>
            <Object>
              <Type>Database rows</Type>
              <xsl:if test="data[normalize-space(@name)='database']/@value[normalize-space(.)]">
                <Name>
                  <xsl:value-of select="(data[normalize-space(@name)='database']/@value)[1]"/>
                </Name>
              </xsl:if>
            </Object>
          </After>
          <xsl:variable name="verb_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^statement: (\w+)[\s\S]*$')"/>
          <xsl:sequence select="mcp:data('verb', $verb_parts/fn:match//fn:group[@nr=1])"/>
        </Update>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'delete': records where verb = DELETE. Writes a Delete event (TypeId Delete-Rows) from message, verb,
       database (verb extracted from message). -->
  <xsl:template match="node()" mode="event_type_delete">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Delete-Rows</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Delete>
          <Object>
            <Type>Database rows</Type>
            <xsl:apply-templates select="." mode="name"/>
          </Object>
          <xsl:variable name="verb_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^statement: (\w+)[\s\S]*$')"/>
          <xsl:sequence select="mcp:data('verb', $verb_parts/fn:match//fn:group[@nr=1])"/>
        </Delete>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'connect', 'disconnect', 'query', 'update', 'delete' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='time']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd HH:mm:ss.SSS', 'UTC')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'connect', 'query', 'update', 'delete' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <xsl:apply-templates select="." mode="system"/>
      <Generator>PostgreSQL</Generator>
      <xsl:apply-templates select="." mode="device"/>
      <xsl:apply-templates select="." mode="user"/>
    </EventSource>
  </xsl:template>
  <!-- system: shared by the rules 'connect', 'disconnect', 'query', 'update', 'delete' -->
  <xsl:template match="node()" mode="system">
    <System>
      <Name>Finance Database</Name>
      <Environment>Eval</Environment>
    </System>
  </xsl:template>
  <!-- device: shared by the rules 'connect', 'disconnect', 'query', 'update', 'delete' -->
  <xsl:template match="node()" mode="device">
    <Device>
      <HostName>pg01</HostName>
    </Device>
  </xsl:template>
  <!-- user: shared by the rules 'connect', 'disconnect', 'query', 'update', 'delete' -->
  <xsl:template match="node()" mode="user">
    <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
        </Id>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- authenticate_user: shared by the rules 'connect', 'disconnect' -->
  <xsl:template match="node()" mode="authenticate_user">
    <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
        </Id>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- description: shared by the rules 'query', 'update', 'delete' -->
  <xsl:template match="node()" mode="description">
    <xsl:if test="data[normalize-space(@name)='message']/@value[normalize-space(.)]">
      <Description>
        <xsl:value-of select="(data[normalize-space(@name)='message']/@value)[1]"/>
      </Description>
    </xsl:if>
  </xsl:template>
  <!-- name: shared by the rules 'query', 'delete' -->
  <xsl:template match="node()" mode="name">
    <xsl:if test="data[normalize-space(@name)='database']/@value[normalize-space(.)]">
      <Name>
        <xsl:value-of select="(data[normalize-space(@name)='database']/@value)[1]"/>
      </Name>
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
</xsl:stylesheet>
