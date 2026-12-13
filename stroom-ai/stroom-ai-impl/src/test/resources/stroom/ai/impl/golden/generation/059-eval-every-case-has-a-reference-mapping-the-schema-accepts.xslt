<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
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
    <xsl:variable name="type" select="*[normalize-space(@key)='type'][normalize-space(.)]"/>
    <xsl:variable name="event_type" select="*[normalize-space(@key)='eventType'][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="mcp:values($event_type) = 'user.session.start'">
        <xsl:apply-templates select="." mode="event_type_new_session_start"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_type) = 'user.session.end'">
        <xsl:apply-templates select="." mode="event_type_new_session_end"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_type) = 'user.account.lock'">
        <xsl:apply-templates select="." mode="event_type_new_account_lock"/>
      </xsl:when>
      <xsl:when test="mcp:values($type) = 'login'">
        <xsl:apply-templates select="." mode="event_type_legacy_login"/>
      </xsl:when>
      <xsl:when test="mcp:values($type) = 'logout'">
        <xsl:apply-templates select="." mode="event_type_legacy_logout"/>
      </xsl:when>
      <xsl:when test="mcp:values($type) = 'password_change'">
        <xsl:apply-templates select="." mode="event_type_legacy_password_change"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('eventType=', string(($event_type)[1])), concat('type=', string(($type)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('actor', 'alternateId', 'client', 'eventType', 'ip', 'ipAddress', 'ok', 'outcome', 'published', 'reason', 'result', 'ts', 'type', 'user'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
      <xsl:variable name="mcp_record" select="."/>
      <xsl:variable name="mcp_read" as="xs:string*" select="('actor.alternateId', 'client.ipAddress', 'eventType', 'ip', 'ok', 'outcome.reason', 'outcome.result', 'published', 'ts', 'type', 'user')"/>
      <xsl:for-each select="*[normalize-space(@key) = ('actor', 'client', 'outcome')]//*[not(*)][normalize-space(.)]">
        <xsl:variable name="mcp_path" select="replace(string-join(for $k in ancestor-or-self::*[@key][. &gt;&gt; $mcp_record]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''), '^\.', '')"/>
        <xsl:if test="not(some $read in $mcp_read satisfies ($mcp_path = $read or starts-with($mcp_path, concat($read, '.')) or starts-with($mcp_path, concat($read, &quot;['&quot;))))">
          <xsl:variable name="mcp_unread" select="concat('mcp-unread:', $mcp_path)"/>
          <xsl:if test="not(string(stroom:get($mcp_unread)))">
            <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
            <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', $mcp_path, ' (map it, or list it in ignored_fields to leave it out)'))"/>
          </xsl:if>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'new session start': records where eventType = user.session.start. Writes an Authenticate event (TypeId
       Authenticate-Logon) from eventType, published, actor.alternateId, client.ipAddress, outcome.result,
       outcome.reason. -->
  <xsl:template match="node()" mode="event_type_new_session_start">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>A user signed in, or tried to</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:variable name="outcome_reason" select="*[normalize-space(@key)='outcome']/*[normalize-space(@key)='reason'][normalize-space(.)]"/>
          <xsl:variable name="outcome_result" select="*[normalize-space(@key)='outcome']/*[normalize-space(@key)='result'][normalize-space(.)]"/>
          <xsl:if test="$outcome_result[1] = ('SUCCESS', 'FAILURE') or $outcome_reason">
            <Outcome>
              <xsl:if test="$outcome_result[1] = ('SUCCESS', 'FAILURE')">
                <Success>
                  <xsl:value-of select="if ($outcome_result[1] = 'SUCCESS') then 'true' else 'false'"/>
                </Success>
              </xsl:if>
              <xsl:if test="$outcome_reason">
                <Description>
                  <xsl:value-of select="$outcome_reason[1]"/>
                </Description>
              </xsl:if>
            </Outcome>
          </xsl:if>
          <xsl:sequence select="mcp:data('eventType', *[normalize-space(@key)='eventType'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'new session end': records where eventType = user.session.end. Writes an Authenticate event (TypeId
       Authenticate-Logoff) from eventType, published, actor.alternateId, client.ipAddress. -->
  <xsl:template match="node()" mode="event_type_new_session_end">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <Description>A user signed out</Description>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:sequence select="mcp:data('eventType', *[normalize-space(@key)='eventType'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'new account lock': records where eventType = user.account.lock. Writes an Authenticate event (TypeId
       Lock-UserAccount) from eventType, published, actor.alternateId, client.ipAddress. -->
  <xsl:template match="node()" mode="event_type_new_account_lock">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Lock-UserAccount</TypeId>
        <Description>An account was locked</Description>
        <Authenticate>
          <Action>AccountLock</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:sequence select="mcp:data('eventType', *[normalize-space(@key)='eventType'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'legacy login': records where type = login. Writes an Authenticate event (TypeId Authenticate-Logon) from
       type, ts, user, ip, ok. -->
  <xsl:template match="node()" mode="event_type_legacy_login">
    <Event>
      <xsl:apply-templates select="." mode="event_time_2"/>
      <xsl:apply-templates select="." mode="event_source_2"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>A user signed in, or tried to</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:sequence select="mcp:data('type', *[normalize-space(@key)='type'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'legacy logout': records where type = logout. Writes an Authenticate event (TypeId Authenticate-Logoff)
       from type, ts, user, ip. -->
  <xsl:template match="node()" mode="event_type_legacy_logout">
    <Event>
      <xsl:apply-templates select="." mode="event_time_2"/>
      <xsl:apply-templates select="." mode="event_source_2"/>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <Description>A user signed out</Description>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <xsl:sequence select="mcp:data('type', *[normalize-space(@key)='type'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'legacy password change': records where type = password_change. Writes an Authenticate event (TypeId
       Authenticate-PasswordChange) from type, ts, user, ip, ok. -->
  <xsl:template match="node()" mode="event_type_legacy_password_change">
    <Event>
      <xsl:apply-templates select="." mode="event_time_2"/>
      <xsl:apply-templates select="." mode="event_source_2"/>
      <EventDetail>
        <TypeId>Authenticate-PasswordChange</TypeId>
        <Description>A user changed their password</Description>
        <Authenticate>
          <Action>ChangePassword</Action>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:sequence select="mcp:data('type', *[normalize-space(@key)='type'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'new session start', 'new session end', 'new account lock' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='published'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='published'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ss.SSSX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'new session start', 'new session end', 'new account lock' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <xsl:apply-templates select="." mode="system"/>
      <Generator>idp</Generator>
      <xsl:apply-templates select="." mode="device"/>
      <xsl:if test="*[normalize-space(@key)='client']/*[normalize-space(@key)='ipAddress'][normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(*[normalize-space(@key)='client']/*[normalize-space(@key)='ipAddress'])[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:variable name="actor_alternate_id" select="*[normalize-space(@key)='actor']/*[normalize-space(@key)='alternateId'][normalize-space(.)]"/>
      <xsl:if test="$actor_alternate_id">
        <User>
          <Id>
            <xsl:value-of select="mcp:strip_domain($actor_alternate_id[1])"/>
          </Id>
          <xsl:if test="$actor_alternate_id and matches(string(($actor_alternate_id)[1]), '[\\@]')">
            <Domain>
              <xsl:value-of select="mcp:domain($actor_alternate_id[1])"/>
            </Domain>
          </xsl:if>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- system: shared by the rules 'new session start', 'new session end', 'new account lock', 'legacy login', 'legacy
       logout', 'legacy password change' -->
  <xsl:template match="node()" mode="system">
    <System>
      <Name>Identity Provider</Name>
      <Environment>Eval</Environment>
    </System>
  </xsl:template>
  <!-- device: shared by the rules 'new session start', 'new session end', 'new account lock', 'legacy login', 'legacy
       logout', 'legacy password change' -->
  <xsl:template match="node()" mode="device">
    <Device>
      <HostName>idp.example.org</HostName>
    </Device>
  </xsl:template>
  <!-- user: shared by the rules 'new session start', 'new session end', 'new account lock' -->
  <xsl:template match="node()" mode="user">
    <xsl:variable name="actor_alternate_id" select="*[normalize-space(@key)='actor']/*[normalize-space(@key)='alternateId'][normalize-space(.)]"/>
    <xsl:if test="$actor_alternate_id">
      <User>
        <Id>
          <xsl:value-of select="mcp:strip_domain($actor_alternate_id[1])"/>
        </Id>
        <xsl:if test="$actor_alternate_id and matches(string(($actor_alternate_id)[1]), '[\\@]')">
          <Domain>
            <xsl:value-of select="mcp:domain($actor_alternate_id[1])"/>
          </Domain>
        </xsl:if>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- event_time_2: shared by the rules 'legacy login', 'legacy logout', 'legacy password change' -->
  <xsl:template match="node()" mode="event_time_2">
    <xsl:if test="*[normalize-space(@key)='ts'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='ts'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source_2: shared by the rules 'legacy login', 'legacy logout', 'legacy password change' -->
  <xsl:template match="node()" mode="event_source_2">
    <EventSource>
      <xsl:apply-templates select="." mode="system"/>
      <Generator>idp</Generator>
      <xsl:apply-templates select="." mode="device"/>
      <xsl:if test="*[normalize-space(@key)='ip'][normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(*[normalize-space(@key)='ip'])[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='user'][normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(*[normalize-space(@key)='user'])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- authenticate_user: shared by the rules 'legacy login', 'legacy logout', 'legacy password change' -->
  <xsl:template match="node()" mode="authenticate_user">
    <xsl:if test="*[normalize-space(@key)='user'][normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="(*[normalize-space(@key)='user'])[1]"/>
        </Id>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- outcome: shared by the rules 'legacy login', 'legacy password change' -->
  <xsl:template match="node()" mode="outcome">
    <xsl:if test="*[normalize-space(@key)='ok'][normalize-space(.)]">
      <Outcome>
        <Success>
          <xsl:value-of select="(*[normalize-space(@key)='ok'])[1]"/>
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
  <xsl:function name="mcp:domain" as="xs:string?">
    <xsl:param name="value" as="item()?"/>
    <xsl:sequence select="replace($value, '^(?:([^\\]*)\\.*|[^@]*@(.*))$', '$1$2')"/>
  </xsl:function>
  <xsl:function name="mcp:strip_domain" as="xs:string?">
    <xsl:param name="value" as="item()?"/>
    <xsl:sequence select="replace(replace($value, '^[^\\]*\\', ''), '@.*$', '')"/>
  </xsl:function>
</xsl:stylesheet>
