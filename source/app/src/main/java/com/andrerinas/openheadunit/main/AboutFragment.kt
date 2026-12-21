package com.andrerinas.openheadunit.main

import android.os.Build
import android.os.Bundle
import android.text.Html
import android.text.Spanned
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.R
import com.google.android.material.appbar.MaterialToolbar
import java.util.Calendar

class AboutFragment : Fragment() {

    companion object {
        /** DPCar 仓库（GitHub）：源码、Issues 与 Release 都指向这里。 */
        private const val REPO_URL = "https://github.com/nuking303/DPcar"
        /** 问题反馈（GitHub Issues）。 */
        private const val ISSUES_URL = "https://github.com/nuking303/DPcar/issues"
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_about, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val toolbar = view.findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener {
            findNavController().popBackStack()
        }

        val copyrightText = view.findViewById<TextView>(R.id.copyright_text)
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        copyrightText.text = getString(R.string.copyright, currentYear)

        // 关于页只保留：应用简介 + 本仓库链接。
        // 上游致谢、许可证全文与更新日志不再堆在这里（0.2.9.6 用户要求精简）。
        val contentText = view.findViewById<TextView>(R.id.about_content_text)
        val sb = StringBuilder()
        sb.append("<h3>DPcar v")
            .append(com.andrerinas.openheadunit.BuildConfig.VERSION_NAME)
            .append("</h3>")
        sb.append(getString(R.string.about_intro))
        sb.append("<br/><br/>")
        sb.append("<a href=\"").append(REPO_URL).append("\">")
        sb.append(getString(R.string.about_repo_link)).append("</a>")
        sb.append("<br/><a href=\"").append(ISSUES_URL).append("\">")
        sb.append("GitHub Issues").append("</a>\n")
        // DPCar 0.1.0：捐助名单已删除（旧项目捐赠者名单不适用于本项目）；保留上游开源致谢。
        sb.append("<br/><br/><b>").append(getString(R.string.about_thanks_title)).append("</b><br/>")
        sb.append(getString(R.string.about_thanks_body))
        // DPCar 0.1.0 合规：交互界面展示 Appropriate Legal Notices（AGPL-3.0、无担保）与许可/源码链接。
        sb.append("<br/><br/>").append(getString(R.string.about_license_notice))
        sb.append(" <a href=\"").append(REPO_URL).append("/blob/main/LICENSE\">AGPL-3.0</a>")
        sb.append(" · <a href=\"").append(REPO_URL).append("/blob/main/THIRD_PARTY_NOTICES.md\">THIRD_PARTY_NOTICES</a>\n")
        contentText.text = fromHtml(sb.toString())
        contentText.movementMethod = android.text.method.LinkMovementMethod.getInstance()
    }

    private fun fromHtml(html: String): Spanned {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(html)
        }
    }
}
