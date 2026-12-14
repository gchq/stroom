<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fn="http://www.w3.org/2005/xpath-functions" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs fn mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:function name="mcp:json-to-xml" as="node()?">
    <xsl:param name="text" as="item()*"/>
    <xsl:variable name="json" select="string(($text)[1])"/>
    <xsl:if test="normalize-space($json)">
      <xsl:try>
        <xsl:variable name="parsed" select="json-to-xml($json)"/>
        <xsl:sequence select="if ($parsed/*[local-name() = 'string'] and matches($parsed/*, '^\s*[\[{]')) then mcp:json-to-xml(string($parsed/*)) else $parsed"/>
        <xsl:catch/>
      </xsl:try>
    </xsl:if>
  </xsl:function>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/array/map | /map/array/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="text_pairs" select="mcp:pairs((mcp:json-to-xml(*[@key='payload'])/*/*[@key='msg'])[normalize-space(.)], 'mixed')"/>
    <xsl:variable name="action" select="$text_pairs('action')[1][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$action = 'LOGIN'">
        <xsl:apply-templates select="." mode="event_type_logon"/>
      </xsl:when>
      <xsl:when test="$action = 'LOGOUT'">
        <xsl:apply-templates select="." mode="event_type_logoff"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('action=', string(($action)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('host', 'payload'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
      <xsl:variable name="mcp_record" select="."/>
      <xsl:variable name="mcp_read" as="xs:string*" select="('action', 'host', 'payload.msg', 'payload.ts', 'result', 'src', 'user')"/>
      <xsl:for-each select="*[normalize-space(@key) = ('payload')]/descendant-or-self::*[not(*)][normalize-space(.)]">
        <xsl:variable name="mcp_path" select="replace(string-join(for $k in ancestor-or-self::*[@key][. &gt;&gt; $mcp_record]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''), '^\.', '')"/>
        <xsl:choose>
          <xsl:when test="some $read in $mcp_read satisfies (starts-with($read, concat($mcp_path, '.')) or starts-with($read, concat($mcp_path, '[''')))">
            <xsl:variable name="mcp_held" select="mcp:json-to-xml(.)"/>
            <xsl:choose>
              <xsl:when test="$mcp_held">
                <xsl:for-each select="$mcp_held//*[not(*)][normalize-space(.)]">
                  <xsl:variable name="mcp_held_path" select="concat($mcp_path, string-join(for $k in ancestor-or-self::*[@key]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''))"/>
                  <xsl:if test="not(some $read in $mcp_read satisfies ($mcp_held_path = $read or starts-with($mcp_held_path, concat($read, '.')) or starts-with($mcp_held_path, concat($read, '['''))))">
                    <xsl:variable name="mcp_unread" select="concat('mcp-unread:', $mcp_held_path)"/>
                    <xsl:if test="not(string(stroom:get($mcp_unread)))">
                      <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
                      <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', $mcp_held_path, ' (map it, or list it in ignored_fields to leave it out)'))"/>
                    </xsl:if>
                  </xsl:if>
                </xsl:for-each>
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
  <!-- Rule 'logon': records where action = LOGIN. Writes an Authenticate event (TypeId Authenticate-Logon) from
       action (extracted from an xpath). -->
  <xsl:template match="node()" mode="event_type_logon">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:variable name="text_pairs" select="mcp:pairs((mcp:json-to-xml(*[@key='payload'])/*/*[@key='msg'])[normalize-space(.)], 'mixed')"/>
          <xsl:sequence select="mcp:data('result', $text_pairs('result')[1])"/>
          <xsl:sequence select="mcp:data('action', $text_pairs('action')[1])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'logoff': records where action = LOGOUT. Writes an Authenticate event (TypeId Authenticate-Logoff) from
       action (extracted from an xpath). -->
  <xsl:template match="node()" mode="event_type_logoff">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:apply-templates select="." mode="outcome"/>
          <xsl:variable name="text_pairs" select="mcp:pairs((mcp:json-to-xml(*[@key='payload'])/*/*[@key='msg'])[normalize-space(.)], 'mixed')"/>
          <xsl:sequence select="mcp:data('result', $text_pairs('result')[1])"/>
          <xsl:sequence select="mcp:data('action', $text_pairs('action')[1])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:variable name="event_time_time_created" select="(mcp:json-to-xml(*[@key='payload'])/*/*[@key='ts'])[normalize-space(.)]"/>
    <xsl:if test="exists($event_time_time_created)">
      <EventTime>
        <TimeCreated>
          <xsl:if test="count($event_time_time_created) gt 1">
            <xsl:sequence select="stroom:log('WARN', concat('Several values (', count($event_time_time_created), ') for ', 'EventTime/TimeCreated, only the first written (repeat: true writes each): record ', stroom:record-no()))"/>
          </xsl:if>
          <xsl:value-of select="stroom:format-date((let $v := $event_time_time_created[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>Gateway</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>gateway</Generator>
      <xsl:if test="*[normalize-space(@key)='host'][normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(*[normalize-space(@key)='host'])[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:variable name="text_pairs" select="mcp:pairs((mcp:json-to-xml(*[@key='payload'])/*/*[@key='msg'])[normalize-space(.)], 'mixed')"/>
      <xsl:if test="$text_pairs('src')[1][normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="($text_pairs('src')[1])[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:if test="$text_pairs('user')[1][normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="($text_pairs('user')[1])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- user: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="user">
    <xsl:variable name="text_pairs" select="mcp:pairs((mcp:json-to-xml(*[@key='payload'])/*/*[@key='msg'])[normalize-space(.)], 'mixed')"/>
    <xsl:if test="$text_pairs('user')[1][normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="($text_pairs('user')[1])[1]"/>
        </Id>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- outcome: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="outcome">
    <xsl:variable name="text_pairs" select="mcp:pairs((mcp:json-to-xml(*[@key='payload'])/*/*[@key='msg'])[normalize-space(.)], 'mixed')"/>
    <xsl:if test="($text_pairs('result')[1])[1] = ('success', 'failure')">
      <Outcome>
        <Success>
          <xsl:value-of select="if (($text_pairs('result')[1])[1] = 'success') then 'true' else 'false'"/>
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
  <xsl:function name="mcp:pairs" as="map(xs:string, xs:string*)">
    <!-- A text's key/value pairs in one pass, left to right: each key to its values in text order. Its regular
       expressions are Java's (the ;j flag), as the tools read them -->
    <xsl:param name="text" as="item()*"/>
    <xsl:param name="style" as="xs:string"/>
    <xsl:variable name="read" select="if ($style eq 'mixed') then ('(?:^|[\s,;|&amp;&quot;\[\](){}&lt;&gt;]|(?&lt;!\p{L})'')((?=\p{L})(?&lt;=^|^''|[^\p{L}]''|[,;|&amp;\t?&quot;\[\](){}&lt;&gt;]|[,;|&amp;\t?''&quot;\[\](){}&lt;&gt;][ \t]{1,20}|^[ \t]{1,20}|[ \t][-:][ \t]{1,20})\p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*(?: \p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*){0,3}(?=:[ \t]| = )|[\p{L}_][\p{L}0-9_.-]*)(=&quot;[^&quot;\\]*+(?:\\.[^&quot;\\]*+)*+&quot;|=''[^''\\]*+(?:\\.[^''\\]*+)*+''|:[ \t]\[[^\[\]]*+\]| = \s*+&quot;?(?:[^;|\[\](){}&lt;&gt;&quot;\s,]++|(?!(?:\s*[;|\[\](){}&lt;&gt;&quot;\t]|\s*,\s*\p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*(?: \p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*){0,3}(?: = |=|:[ \t])|\s+-\s+(?:\[|\p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*(?: \p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*){0,3}(?: = |: ))|\s+:\s|\s+[\p{L}_][\p{L}0-9_.-]*(?:''\p{L}[\p{L}0-9_.-]*)*(?: = |=|:[ \t])|\s*$))(?:\s++|,))*+&quot;?|:[ \t]\s*+&quot;?(?:[^;|\[\](){}&lt;&gt;&quot;\s,]++|(?!(?:\s*[;|\[\](){}&lt;&gt;&quot;\t]|\s*,\s*\p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*(?: \p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*){0,3}(?: = |=|:[ \t])|\s+-\s+(?:\[|\p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*(?: \p{L}[\p{L}0-9_-]*(?:''\p{L}[\p{L}0-9_-]*)*){0,3}(?: = |: ))|\s+:\s|\s+[\p{L}_][\p{L}0-9_.-]*(?:''\p{L}[\p{L}0-9_.-]*)*(?: = |=|:[ \t])|\s*$))(?:\s++|,))*+&quot;?|=[^&amp;=\s]*+(?=&amp;[\p{L}_][\p{L}0-9_.-]*=)|=[^\|=\s]*+(?=\|[\p{L}_][\p{L}0-9_.-]*=)|=[^\s,;&quot;]*?(?=[\s,;&quot;]|[\])}&gt;](?:[\s,;&quot;\])}&gt;]|$)|$))', '^(?:=&quot;(.*)&quot;|=''(.*)''|:[ \t]\[(.*)\]| = \s*&quot;?(.*?)&quot;?|:[ \t]\s*&quot;?(.*?)&quot;?|=(.*))\z', '$1$2$3$4$5$6') else ()"/>
    <xsl:map>
      <xsl:for-each-group select="analyze-string(string($text[1]), $read[1], ';j')/*:match" group-by="string(*:group[@nr = 1])">
        <xsl:map-entry key="current-grouping-key()" select="for $pair in current-group() return replace(string($pair/*:group[@nr = 2]), $read[2], $read[3], 's;j')"/>
      </xsl:for-each-group>
    </xsl:map>
  </xsl:function>
</xsl:stylesheet>
