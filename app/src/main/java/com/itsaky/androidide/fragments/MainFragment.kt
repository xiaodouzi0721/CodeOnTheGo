package com.itsaky.androidide.fragments

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.itsaky.androidide.R
import com.itsaky.androidide.utils.BasicBuildInfo
import com.itsaky.androidide.activities.editor.HelpActivity
import com.itsaky.androidide.adapters.MainActionsListAdapter
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.ActionItem
import com.itsaky.androidide.actions.ActionsRegistry
import com.itsaky.androidide.actions.internal.DefaultActionsRegistry
import com.itsaky.androidide.databinding.FragmentMainBinding
import com.itsaky.androidide.dnd.handleGitUrlDrop
import com.itsaky.androidide.idetooltips.TooltipManager
import com.itsaky.androidide.idetooltips.TooltipTag.MAIN_GET_STARTED
import com.itsaky.androidide.viewmodel.MainViewModel
import org.adfa.constants.CONTENT_KEY
import org.adfa.constants.CONTENT_TITLE_KEY
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class MainFragment : BaseFragment() {
	private val viewModel by activityViewModel<MainViewModel>()
	private var binding: FragmentMainBinding? = null

	companion object {
		const val KEY_TOOLTIP_URL = "tooltip_url"
	}

	private val registry by lazy { ActionsRegistry.getInstance() }

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		binding = FragmentMainBinding.inflate(inflater, container, false)
		return binding!!.root
	}

	private val onClick: (ActionItem, View) -> Unit = { action, _ ->
		ifAttached {
			val actionData = createActionData()
			if (action.enabled && registry is DefaultActionsRegistry) {
				(registry as DefaultActionsRegistry).executeAction(action, actionData)
			}
		}
	}

	private val onLongClick: (ActionItem, View) -> Boolean = { action, view ->
		ifAttached {
			val tag = action.retrieveTooltipTag(false)
			if (tag.isNotEmpty()) {
				TooltipManager.showIdeCategoryTooltip(requireContext(), view, tag)
			}
		}
		true
	}

	override fun onViewCreated(
		view: View,
		savedInstanceState: Bundle?,
	) {
		super.onViewCreated(view, savedInstanceState)

		binding!!.versionLabel.apply {
			text = BasicBuildInfo.formatVersion()
			isVisible = BasicBuildInfo.hasReleaseVersion
		}


		binding!!.headerContainer?.setOnLongClickListener {
			ifAttached { TooltipManager.showIdeCategoryTooltip(requireContext(), it, MAIN_GET_STARTED) }
			true
		}
		// Landscape layout uses "greeting" instead of "headerContainer"

		binding!!.greeting?.setOnLongClickListener {
			ifAttached { TooltipManager.showIdeCategoryTooltip(requireContext(), it, MAIN_GET_STARTED) }
			true
		}

		binding!!.greetingText.setOnLongClickListener {
			ifAttached { TooltipManager.showIdeCategoryTooltip(requireContext(), it, MAIN_GET_STARTED) }
			true
		}


		handleGitUrlDrop(
			shouldAcceptDrop = {
				isVisible &&
				viewModel.currentScreen.value == MainViewModel.SCREEN_MAIN
			},
			onDropped = viewModel::requestCloneRepository
		)
	}

	private fun openQuickstartPageAction() {
		val intent =
			Intent(requireContext(), HelpActivity::class.java).apply {
				putExtra(CONTENT_KEY, getString(R.string.quickstart_url))
				putExtra(CONTENT_TITLE_KEY, R.string.back_to_cogo)
			}
		startActivity(intent)
	}

	override fun onResume() {
		super.onResume()
		reloadActions()
	}

	private fun reloadActions() {
		val actionData = createActionData()
		val actions = registry.getActions(ActionItem.Location.MAIN_SCREEN)
			.values
			.onEach { it.prepare(actionData) }
			.filter { it.visible }
			.sortedWith(compareBy({ it.order }, { it.id }))

		// Portrait: single list. Landscape: first 3 (Create, Open, Delete) in middle, last 3 (Terminal, Preferences, Docs) on right.
		val leftActions = if (binding!!.actionsRight != null) actions.take(3) else actions
		binding!!.actions.adapter = MainActionsListAdapter(leftActions, onClick, onLongClick)
		binding!!.actionsRight?.adapter = MainActionsListAdapter(actions.drop(3), onClick, onLongClick)
		val mainList = binding!!.actions
		mainList.post { fitActionList(mainList) }
		binding!!.actionsRight?.let { right -> right.post { fitActionList(right) } }
	}

	/**
	 * 菜单不滚动也不被裁切: the rows are measured against the space actually left on screen, so every
	 * entry (关于 included) is fully visible on any phone. Scrolling stays available only when even
	 * the minimum row height does not fit.
	 */
	private fun fitActionList(list: RecyclerView) {
		// post() can run after the screen is gone (navigating away, or a language change re-creating
		// MainActivity): the fragment then has no context and `resources` throws (a real crash seen on
		// 2026-12-10). Take the metrics from the view instead, and skip when the fragment is detached.
		if (!isAdded) return
		val d = list.context?.resources?.displayMetrics?.density ?: return
		val count = list.adapter?.itemCount ?: 0
		if (count <= 0) return
		val gap = list.height - list.paddingTop - list.paddingBottom
		if (gap <= 0) return
		// layout_main_action_item keeps 2 dp above and below each row for the ripple: that is the button's height.
		val perRow = gap / count - (4 * d).toInt()
		val minHeight = (48 * d).toInt()
		val maxHeight = (60 * d).toInt()
		list.isNestedScrollingEnabled = perRow < minHeight
		val adapter = list.adapter as? MainActionsListAdapter ?: return
		adapter.rowHeightPx = perRow.coerceIn(minHeight, maxHeight)
		adapter.notifyDataSetChanged()
	}

	private fun createActionData(): ActionData {
		return ActionData.create(requireActivity()).apply {
			put(MainViewModel::class.java, viewModel)
		}
	}

	override fun onDestroyView() {
		super.onDestroyView()
		binding = null
	}
}
