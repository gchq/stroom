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
    <xsl:choose>
      <xsl:when test="exists($message[matches(., '^User \S+ logged in')])">
        <xsl:apply-templates select="." mode="event_type_logon"/>
      </xsl:when>
      <xsl:when test="exists($message[matches(., '^User \S+ logged out')])">
        <xsl:apply-templates select="." mode="event_type_logoff"/>
      </xsl:when>
      <xsl:when test="exists($message[matches(., '^Login failed')])">
        <xsl:apply-templates select="." mode="event_type_logon_failed"/>
      </xsl:when>
      <xsl:when test="exists($message[matches(., '^Invoice \d+ created')])">
        <xsl:apply-templates select="." mode="event_type_invoice"/>
      </xsl:when>
      <xsl:when test="data[normalize-space(@name)='level']/@value = 'ERROR'">
        <xsl:apply-templates select="." mode="event_type_payment_error"/>
      </xsl:when>
      <xsl:when test="exists($message[matches(., '^Setting ')])">
        <xsl:apply-templates select="." mode="event_type_config"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('message=', string(($message)[1])), concat('level=', string((data[normalize-space(@name)='level']/@value[normalize-space(.)])[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('level', 'logger', 'message', 'time'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'logon': records where message matches ^User \S+ logged in. Writes an Authenticate event (TypeId
       Authenticate-Logon) from user (extracted from message). -->
  <xsl:template match="node()" mode="event_type_logon">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'logoff': records where message matches ^User \S+ logged out. Writes an Authenticate event (TypeId
       Authenticate-Logoff) from user (extracted from message). -->
  <xsl:template match="node()" mode="event_type_logoff">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="user"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'logon-failed': records where message matches ^Login failed. Writes an Authenticate event (TypeId
       Authenticate-FailedLogon) from failed_user, message (failed_user extracted from message). -->
  <xsl:template match="node()" mode="event_type_logon_failed">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-FailedLogon</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:variable name="message" select="data[normalize-space(@name)='message']/@value[normalize-space(.)]"/>
          <xsl:variable name="failed_user_parts" select="analyze-string(string($message[1]), '^Login failed for user (\S+) from ([\d.]+).*$')"/>
          <xsl:if test="$failed_user_parts/fn:match//fn:group[@nr=1][normalize-space(.)]">
            <User>
              <Id>
                <xsl:value-of select="($failed_user_parts/fn:match//fn:group[@nr=1])[1]"/>
              </Id>
            </User>
          </xsl:if>
          <Outcome>
            <Success>false</Success>
            <xsl:if test="$message">
              <Description>
                <xsl:value-of select="$message[1]"/>
              </Description>
            </xsl:if>
          </Outcome>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'invoice': records where message matches ^Invoice \d+ created. Writes a Create event (TypeId
       Create-Invoice) from message. -->
  <xsl:template match="node()" mode="event_type_invoice">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Create-Invoice</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Create>
          <Object>
            <Type>Invoice</Type>
            <xsl:if test="data[normalize-space(@name)='message']/@value[normalize-space(.)]">
              <Description>
                <xsl:value-of select="(data[normalize-space(@name)='message']/@value)[1]"/>
              </Description>
            </xsl:if>
          </Object>
        </Create>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'payment-error': records where level = ERROR. Writes an Alert event (TypeId Alert-PaymentError) from
       level, message. -->
  <xsl:template match="node()" mode="event_type_payment_error">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Alert-PaymentError</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Alert>
          <Type>Error</Type>
          <xsl:if test="data[normalize-space(@name)='message']/@value[normalize-space(.)]">
            <Description>
              <xsl:value-of select="(data[normalize-space(@name)='message']/@value)[1]"/>
            </Description>
          </xsl:if>
          <xsl:sequence select="mcp:data('level', data[normalize-space(@name)='level']/@value)"/>
        </Alert>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'config': records where message matches ^Setting . Writes an Update event (TypeId Update-Setting) from
       setting, old_value, new_value (extracted from message). -->
  <xsl:template match="node()" mode="event_type_config">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Update-Setting</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Update>
          <xsl:variable name="setting_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^Setting (\S+) changed from (\S+) to (\S+) by (\S+).*$')"/>
          <After>
            <Object>
              <Type>Setting</Type>
              <xsl:if test="$setting_parts/fn:match//fn:group[@nr=1][normalize-space(.)]">
                <Id>
                  <xsl:value-of select="($setting_parts/fn:match//fn:group[@nr=1])[1]"/>
                </Id>
              </xsl:if>
            </Object>
          </After>
          <xsl:sequence select="mcp:data('old_value', $setting_parts/fn:match//fn:group[@nr=2])"/>
          <xsl:sequence select="mcp:data('new_value', $setting_parts/fn:match//fn:group[@nr=3])"/>
        </Update>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'logon', 'logoff', 'logon-failed', 'invoice', 'payment-error', 'config' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='time']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd HH:mm:ss,SSS', 'UTC')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'logon', 'logoff', 'logon-failed', 'invoice', 'payment-error', 'config' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>Billing Service</Name>
        <Environment>Eval</Environment>
        <xsl:sequence select="mcp:data('logger', data[normalize-space(@name)='logger']/@value)"/>
      </System>
      <Generator>Billing Service</Generator>
      <Device>
        <HostName>billing01</HostName>
      </Device>
      <xsl:variable name="message" select="data[normalize-space(@name)='message']/@value[normalize-space(.)]"/>
      <xsl:variable name="setting_parts" select="analyze-string(string($message[1]), '^Setting (\S+) changed from (\S+) to (\S+) by (\S+).*$')"/>
      <xsl:variable name="customer_parts" select="analyze-string(string($message[1]), '^.*?\(customer (\S+)\)[\s\S]*$')"/>
      <xsl:variable name="failed_user_parts" select="analyze-string(string($message[1]), '^Login failed for user (\S+) from ([\d.]+).*$')"/>
      <xsl:variable name="user_parts" select="analyze-string(string($message[1]), '^User (\S+) logged.*$')"/>
      <xsl:if test="exists((($user_parts/fn:match//fn:group[@nr=1], $failed_user_parts/fn:match//fn:group[@nr=1], $customer_parts/fn:match//fn:group[@nr=1], $setting_parts/fn:match//fn:group[@nr=4])[normalize-space(.)][1])[normalize-space(.)])">
        <User>
          <Id>
            <xsl:value-of select="(($user_parts/fn:match//fn:group[@nr=1], $failed_user_parts/fn:match//fn:group[@nr=1], $customer_parts/fn:match//fn:group[@nr=1], $setting_parts/fn:match//fn:group[@nr=4])[normalize-space(.)][1])"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- description: shared by the rules 'logon', 'logoff', 'logon-failed', 'invoice', 'payment-error', 'config' -->
  <xsl:template match="node()" mode="description">
    <xsl:if test="data[normalize-space(@name)='message']/@value[normalize-space(.)]">
      <Description>
        <xsl:value-of select="(data[normalize-space(@name)='message']/@value)[1]"/>
      </Description>
    </xsl:if>
  </xsl:template>
  <!-- user: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="user">
    <xsl:variable name="user_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '^User (\S+) logged.*$')"/>
    <xsl:if test="$user_parts/fn:match//fn:group[@nr=1][normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="($user_parts/fn:match//fn:group[@nr=1])[1]"/>
        </Id>
      </User>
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
